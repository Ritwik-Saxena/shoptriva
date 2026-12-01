package com.shoptriva.payment.service;

import com.shoptriva.auth.service.CurrentUserService;
import com.shoptriva.common.exception.PaymentException;
import com.shoptriva.common.exception.PaymentGatewayException;
import com.shoptriva.payment.dto.PaymentResponse;
import com.shoptriva.payment.dto.PaymentVerifyRequest;
import com.shoptriva.payment.gateway.PaymentGateway;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {

    private final CurrentUserService currentUserService;
    private final PaymentGateway paymentGateway;
    private final PaymentTransactionService transactionService;

    // ==========================================
    // 1. INITIATE PAYMENT
    // ==========================================

    @Override
    public PaymentResponse initiatePayment(
            Long orderId,
            String idempotencyKey
    ) {

        String key = validateKey(idempotencyKey);

        Long userId = currentUserService
                .getCurrentUser()
                .getId();

        var result = transactionService.preparePayment(
                orderId,
                userId,
                key
        );

        PaymentResponse payment = result.payment();

        // Do not create duplicate gateway orders
        if (!result.newSession()) {
            return payment;
        }

        PaymentGateway.GatewayOrder gatewayOrder;

        try {

            gatewayOrder = paymentGateway.createOrder(
                    payment.amountMinor(),
                    payment.currency(),
                    "shoptriva_" + payment.paymentId()
            );

        } catch (PaymentGatewayException ex) {

            transactionService.failInitiation(
                    orderId,
                    payment.paymentId(),
                    ex.isUncertainOutcome()
            );

            throw ex;
        }

        return transactionService.completeInitiation(
                orderId,
                payment.paymentId(),
                gatewayOrder
        );
    }

    // ==========================================
    // 2. VERIFY PAYMENT
    // ==========================================

    @Override
    public PaymentResponse verifyPayment(
            PaymentVerifyRequest request
    ) {

        Long userId = currentUserService
                .getCurrentUser()
                .getId();

        PaymentResponse payment =
                transactionService.getPayment(
                        request.paymentId(),
                        userId
                );

        // Use the server-stored gateway order identifier
        if (payment.providerOrderId() == null
                || !payment.providerOrderId()
                .equals(request.razorpayOrderId())) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid Razorpay order ID"
            );
        }

        boolean validSignature =
                paymentGateway.verifyPaymentSignature(
                        payment.providerOrderId(),
                        request.razorpayPaymentId(),
                        request.razorpaySignature()
                );

        if (!validSignature) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid payment signature"
            );
        }

        // Fetch trusted payment details directly from Razorpay
        var gatewayPayment = paymentGateway.fetchPayment(
                request.razorpayPaymentId()
        );

        if (!request.razorpayPaymentId()
                .equals(gatewayPayment.id())) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid gateway payment details"
            );
        }

        return transactionService.applyGatewayPayment(
                payment.orderId(),
                payment.paymentId(),
                gatewayPayment
        );
    }

    // ==========================================
    // 3. GET PAYMENT STATUS
    // ==========================================

    @Override
    public PaymentResponse getPayment(Long paymentId) {

        Long userId = currentUserService
                .getCurrentUser()
                .getId();

        return transactionService.getPayment(
                paymentId,
                userId
        );
    }

    private String validateKey(String key) {

        try {

            if (key != null
                    && UUID.fromString(key).toString().equals(key)) {

                return key;
            }

        } catch (IllegalArgumentException ignored) {
            // Invalid UUID
        }

        throw new PaymentException(
                HttpStatus.BAD_REQUEST,
                "Idempotency-Key must be a canonical UUID"
        );
    }
}
