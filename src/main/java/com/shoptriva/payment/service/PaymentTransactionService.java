package com.shoptriva.payment.service;

import com.shoptriva.checkout.entity.ReservationStatus;
import com.shoptriva.checkout.repository.StockReservationRepository;
import com.shoptriva.checkout.service.StockReservationService;
import com.shoptriva.common.exception.PaymentException;
import com.shoptriva.order.entity.Order;
import com.shoptriva.order.entity.OrderStatus;
import com.shoptriva.order.repository.OrderRepository;
import com.shoptriva.payment.config.PaymentProperties;
import com.shoptriva.payment.dto.PaymentResponse;
import com.shoptriva.payment.entity.*;
import com.shoptriva.payment.gateway.PaymentGateway;
import com.shoptriva.payment.repository.PaymentAttemptRepository;
import com.shoptriva.payment.repository.PaymentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import com.shoptriva.common.outbox.service.OutboxService;
import java.time.Instant;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class PaymentTransactionService {

    private final PaymentRepository paymentRepository;
    private final PaymentAttemptRepository attemptRepository;
    private final OrderRepository orderRepository;
    private final StockReservationRepository reservationRepository;
    private final StockReservationService reservationService;
    private final PaymentProperties properties;
    private final OutboxService outboxService;

    // Sessions that must not be replaced blindly
    private static final Set<PaymentStatus> ACTIVE_STATUSES =
            Set.of(
                    PaymentStatus.INITIATING,
                    PaymentStatus.CREATED,
                    PaymentStatus.UNKNOWN
            );

    // ==========================================
    // 1. PREPARE LOCAL PAYMENT
    // ==========================================

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public InitiationResult preparePayment(
            Long orderId,
            Long userId,
            String key
    ) {

        Order order = lockOrder(orderId);

        validateOwnership(order, userId);

        // Return an existing session for an identical request
        var existing = paymentRepository
                .findByOrderIdAndInitiationKey(orderId, key);

        if (existing.isPresent()) {

            return new InitiationResult(
                    toResponse(existing.get()),
                    false
            );
        }

        validatePayable(order);

        // Reuse any existing active payment session
        var active = paymentRepository
                .findFirstByOrderIdAndStatusInOrderByIdDesc(
                        orderId,
                        ACTIVE_STATUSES
                );

        if (active.isPresent()) {

            return new InitiationResult(
                    toResponse(active.get()),
                    false
            );
        }

        long amountMinor = order.getTotalAmount()
                .movePointRight(2)
                .longValueExact();

        // Razorpay INR payments require at least 100 paise
        if (amountMinor < 100) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "Order amount must be at least INR 1"
            );
        }

        Payment payment = Payment.builder()
                .order(order)
                .provider(PaymentProvider.RAZORPAY)
                .amountMinor(amountMinor)
                .currency("INR")
                .initiationKey(key)
                .status(PaymentStatus.INITIATING)
                .build();

        paymentRepository.saveAndFlush(payment);

        return new InitiationResult(
                toResponse(payment),
                true
        );
    }

    // ==========================================
    // 2. SAVE GATEWAY ORDER
    // ==========================================

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PaymentResponse completeInitiation(
            Long orderId,
            Long paymentId,
            PaymentGateway.GatewayOrder gatewayOrder
    ) {

        Order order = lockOrder(orderId);

        Payment payment = findPayment(paymentId);

        if (!payment.getOrder().getId().equals(orderId)) {

            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "Payment order mismatch"
            );
        }

        if (payment.getStatus() != PaymentStatus.INITIATING) {
            return toResponse(payment);
        }

        // Never accept incorrect gateway order details
        if (payment.getAmountMinor()
                != gatewayOrder.amountMinor()
                || !payment.getCurrency()
                .equals(gatewayOrder.currency())
                || !("shoptriva_" + paymentId)
                .equals(gatewayOrder.receipt())) {

            payment.setStatus(PaymentStatus.UNKNOWN);

            return toResponse(payment);
        }

        payment.setProviderOrderId(gatewayOrder.id());

        if (!isPayable(order)) {

            payment.setStatus(PaymentStatus.EXPIRED);

        } else {

            payment.setStatus(PaymentStatus.CREATED);
        }

        return toResponse(payment);
    }

    // ==========================================
    // 3. HANDLE INITIATION FAILURE
    // ==========================================

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void failInitiation(
            Long orderId,
            Long paymentId,
            boolean uncertain
    ) {

        lockOrder(orderId);

        Payment payment = findPayment(paymentId);

        if (!payment.getOrder().getId().equals(orderId)) {

            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "Payment order mismatch"
            );
        }

        if (payment.getStatus() == PaymentStatus.INITIATING) {

            payment.setStatus(
                    uncertain
                            ? PaymentStatus.UNKNOWN
                            : PaymentStatus.FAILED
            );
        }
    }

    // ==========================================
    // 4. APPLY TRUSTED GATEWAY PAYMENT
    // ==========================================

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PaymentResponse applyGatewayPayment(
            Long orderId,
            Long paymentId,
            PaymentGateway.GatewayPayment gatewayPayment
    ) {

        // Shared lock with the reservation expiry worker
        Order order = lockOrder(orderId);

        Payment payment = findPayment(paymentId);

        if (!payment.getOrder().getId().equals(orderId)
                || payment.getProviderOrderId() == null
                || !payment.getProviderOrderId()
                .equals(gatewayPayment.orderId())) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "Gateway order mismatch"
            );
        }

        boolean captured =
                gatewayPayment.captured()
                        && "captured".equals(gatewayPayment.status());

        PaymentAttempt attempt = attemptRepository
                .findByProviderAndProviderPaymentId(
                        PaymentProvider.RAZORPAY,
                        gatewayPayment.id()
                )
                .orElse(null);

        if (attempt != null) {

            if (!attempt.getPayment().getId().equals(paymentId)) {

                throw new PaymentException(
                        HttpStatus.CONFLICT,
                        "Payment attempt belongs to another session"
                );
            }

            // Do not downgrade previously processed transactions
            if (attempt.getStatus() == PaymentAttemptStatus.CAPTURED
                    || attempt.getStatus() == PaymentAttemptStatus.REFUND_PENDING
                    || attempt.getStatus() == PaymentAttemptStatus.REFUNDED) {

                return toResponse(payment);
            }

        } else {

            attempt = PaymentAttempt.builder()
                    .payment(payment)
                    .provider(PaymentProvider.RAZORPAY)
                    .providerPaymentId(gatewayPayment.id())
                    .amountMinor(gatewayPayment.amountMinor())
                    .currency(gatewayPayment.currency())
                    .status(PaymentAttemptStatus.CREATED)
                    .build();
        }

        attempt.setPaymentMethod(gatewayPayment.method());

        // Failed or authorized payments cannot confirm an order
        if (!captured) {

            switch (gatewayPayment.status()) {

                case "failed" ->
                        attempt.setStatus(
                                PaymentAttemptStatus.FAILED
                        );

                case "authorized" ->
                        attempt.setStatus(
                                PaymentAttemptStatus.AUTHORIZED
                        );

                default -> {
                    // Retain current state
                }
            }

            attemptRepository.save(attempt);

            return toResponse(payment);
        }

        // Validate expected amount and currency
        boolean amountMatches =
                payment.getAmountMinor()
                        == gatewayPayment.amountMinor()
                        && payment.getCurrency()
                        .equals(gatewayPayment.currency());

        // Late payment, duplicate capture or amount mismatch
        Instant eligibilityTime = Instant.now();

        if (!amountMatches || !isPayable(order, eligibilityTime)) {

            attempt.setStatus(
                    PaymentAttemptStatus.REFUND_PENDING
            );

            attemptRepository.save(attempt);

            // Preserve a previously successful payment session
            if (payment.getStatus() != PaymentStatus.COMPLETED) {

                payment.setStatus(
                        PaymentStatus.REFUND_REQUIRED
                );
            }

            return toResponse(payment);
        }

        // Commit inventory reservation.
        // Stock was already deducted during checkout.
        reservationService.commitForOrder(
                orderId,
                eligibilityTime
        );

        attempt.setStatus(PaymentAttemptStatus.CAPTURED);

        attemptRepository.save(attempt);

        payment.setStatus(PaymentStatus.COMPLETED);

        order.setStatus(OrderStatus.CONFIRMED);

// Persist domain event in the same transaction
        outboxService.recordOrderConfirmed(
                order,
                payment
        );

// All local changes commit atomically:
// 1. Payment completion
// 2. Order confirmation
// 3. Stock reservation commitment
// 4. Outbox event persistence

        return toResponse(payment);
    }

    // ==========================================
    // 5. CUSTOMER PAYMENT LOOKUP
    // ==========================================

    @Transactional(readOnly = true)
    public PaymentResponse getPayment(
            Long paymentId,
            Long userId
    ) {

        Payment payment = paymentRepository
                .findByIdAndOrderUserId(paymentId, userId)
                .orElseThrow(() -> new PaymentException(
                        HttpStatus.NOT_FOUND,
                        "Payment not found"
                ));

        return toResponse(payment);
    }

    // ==========================================
    // HELPER METHODS
    // ==========================================

    private Order lockOrder(Long orderId) {

        return orderRepository.findForReservationUpdate(orderId)
                .orElseThrow(() -> new PaymentException(
                        HttpStatus.NOT_FOUND,
                        "Order not found"
                ));
    }

    private Payment findPayment(Long paymentId) {

        return paymentRepository.findById(paymentId)
                .orElseThrow(() -> new PaymentException(
                        HttpStatus.NOT_FOUND,
                        "Payment not found"
                ));
    }

    private void validateOwnership(
            Order order,
            Long userId
    ) {

        if (!order.getUser().getId().equals(userId)) {

            throw new PaymentException(
                    HttpStatus.NOT_FOUND,
                    "Order not found"
            );
        }
    }

    private boolean isPayable(Order order) {

        return isPayable(order, Instant.now());
    }

    private boolean isPayable(
            Order order,
            Instant eligibilityTime
    ) {

        if (order.getStatus() != OrderStatus.PENDING) {
            return false;
        }

        var reservations = reservationRepository
                .findByOrderIdOrderByIdAsc(order.getId());

        return !reservations.isEmpty()
                && reservations.stream().allMatch(reservation ->

                reservation.getStatus()
                        == ReservationStatus.RESERVED

                        && reservation.getExpiresAt()
                        .isAfter(eligibilityTime)
        );
    }

    private void validatePayable(Order order) {

        if (!isPayable(order)) {

            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "Order is no longer eligible for payment"
            );
        }
    }

    private PaymentResponse toResponse(Payment payment) {

        return new PaymentResponse(
                payment.getId(),
                payment.getOrder().getId(),
                payment.getAmountMinor(),
                payment.getCurrency(),
                payment.getProviderOrderId(),
                properties.getKeyId(),
                payment.getStatus(),
                payment.getOrder().getStatus()
        );
    }

    public record InitiationResult(
            PaymentResponse payment,
            boolean newSession
    ) {}
}
