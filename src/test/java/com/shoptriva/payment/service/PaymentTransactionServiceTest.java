package com.shoptriva.payment.service;

import com.shoptriva.checkout.entity.ReservationStatus;
import com.shoptriva.checkout.entity.StockReservation;
import com.shoptriva.checkout.repository.StockReservationRepository;
import com.shoptriva.checkout.service.StockReservationService;
import com.shoptriva.common.exception.PaymentException;
import com.shoptriva.order.entity.Order;
import com.shoptriva.order.entity.OrderStatus;
import com.shoptriva.order.repository.OrderRepository;
import com.shoptriva.payment.config.PaymentProperties;
import com.shoptriva.payment.entity.*;
import com.shoptriva.payment.gateway.PaymentGateway;
import com.shoptriva.payment.repository.PaymentAttemptRepository;
import com.shoptriva.payment.repository.PaymentRepository;
import com.shoptriva.common.outbox.service.OutboxService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentTransactionServiceTest {

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private PaymentAttemptRepository attemptRepository;

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private StockReservationRepository reservationRepository;

    @Mock
    private StockReservationService reservationService;

    @Mock
    private PaymentProperties properties;

    @Mock
    private OutboxService outboxService;

    @InjectMocks
    private PaymentTransactionService service;

    private Order order;

    private Payment payment;

    private StockReservation reservation;

    private static final Long ORDER_ID = 1L;
    private static final Long PAYMENT_ID = 10L;
    private static final Long USER_ID = 100L;

    private static final long AMOUNT_MINOR = 999900L;

    private static final String GATEWAY_ORDER_ID =
            "order_test123";

    private static final String GATEWAY_PAYMENT_ID =
            "pay_test123";

    @BeforeEach
    void setUp() {

        order = mock(Order.class);

        payment = mock(Payment.class);

        reservation = mock(StockReservation.class);
    }

    // ==========================================
    // 1. SUCCESSFUL PAYMENT
    // ==========================================

    @Test
    void shouldConfirmOrderAfterSuccessfulCapture() {

        mockPaymentSession(
                OrderStatus.PENDING,
                PaymentStatus.CREATED
        );

        mockValidReservation();

        when(attemptRepository
                .findByProviderAndProviderPaymentId(
                        PaymentProvider.RAZORPAY,
                        GATEWAY_PAYMENT_ID
                ))
                .thenReturn(Optional.empty());

        service.applyGatewayPayment(
                ORDER_ID,
                PAYMENT_ID,
                capturedPayment(AMOUNT_MINOR, "INR")
        );

        // Verify stock reservation commitment
        verify(reservationService).commitForOrder(
                eq(ORDER_ID),
                any(Instant.class)
        );

        // Verify payment and order confirmation
        verify(payment).setStatus(
                PaymentStatus.COMPLETED
        );

        verify(order).setStatus(
                OrderStatus.CONFIRMED
        );

        // Verify transactional outbox event creation
        verify(outboxService, times(1))
                .recordOrderConfirmed(
                        order,
                        payment
                );

        // Verify captured payment attempt
        ArgumentCaptor<PaymentAttempt> captor =
                ArgumentCaptor.forClass(PaymentAttempt.class);

        verify(attemptRepository).save(
                captor.capture()
        );

        assertEquals(
                PaymentAttemptStatus.CAPTURED,
                captor.getValue().getStatus()
        );

        assertEquals(
                GATEWAY_PAYMENT_ID,
                captor.getValue().getProviderPaymentId()
        );

        // Ensure confirmation happens before event creation
        var inOrder = inOrder(
                payment,
                order,
                outboxService
        );

        inOrder.verify(payment)
                .setStatus(PaymentStatus.COMPLETED);

        inOrder.verify(order)
                .setStatus(OrderStatus.CONFIRMED);

        inOrder.verify(outboxService)
                .recordOrderConfirmed(order, payment);
    }

    // ==========================================
    // 2. DUPLICATE PAYMENT CAPTURE
    // ==========================================

    @Test
    void shouldNotProcessDuplicateCapture() {

        mockPaymentSession(
                OrderStatus.CONFIRMED,
                PaymentStatus.COMPLETED
        );

        PaymentAttempt existingAttempt =
                mock(PaymentAttempt.class);

        when(existingAttempt.getPayment())
                .thenReturn(payment);

        when(existingAttempt.getStatus())
                .thenReturn(PaymentAttemptStatus.CAPTURED);

        when(attemptRepository
                .findByProviderAndProviderPaymentId(
                        PaymentProvider.RAZORPAY,
                        GATEWAY_PAYMENT_ID
                ))
                .thenReturn(Optional.of(existingAttempt));

        var response = service.applyGatewayPayment(
                ORDER_ID,
                PAYMENT_ID,
                capturedPayment(AMOUNT_MINOR, "INR")
        );

        assertEquals(
                PaymentStatus.COMPLETED,
                response.paymentStatus()
        );

        assertEquals(
                OrderStatus.CONFIRMED,
                response.orderStatus()
        );

        // No repeated inventory commitment
        verifyNoInteractions(reservationService);

        // No duplicate payment attempt
        verify(attemptRepository, never())
                .save(any(PaymentAttempt.class));

        verify(order, never())
                .setStatus(any(OrderStatus.class));
        // Duplicate capture must not generate another event
        verifyNoInteractions(outboxService);
    }

    // ==========================================
    // 3. PAYMENT AFTER RESERVATION EXPIRY
    // ==========================================

    @Test
    void shouldRequireRefundForExpiredReservation() {

        mockPaymentSession(
                OrderStatus.PENDING,
                PaymentStatus.CREATED
        );

        when(reservation.getStatus())
                .thenReturn(ReservationStatus.RESERVED);

        when(reservation.getExpiresAt())
                .thenReturn(
                        Instant.now().minusSeconds(60)
                );

        when(reservationRepository
                .findByOrderIdOrderByIdAsc(ORDER_ID))
                .thenReturn(List.of(reservation));

        service.applyGatewayPayment(
                ORDER_ID,
                PAYMENT_ID,
                capturedPayment(AMOUNT_MINOR, "INR")
        );

        assertRefundRequired();
    }

    // ==========================================
    // 4. PAYMENT FOR CANCELLED ORDER
    // ==========================================

    @Test
    void shouldRequireRefundForCancelledOrder() {

        mockPaymentSession(
                OrderStatus.CANCELLED,
                PaymentStatus.CREATED
        );

        service.applyGatewayPayment(
                ORDER_ID,
                PAYMENT_ID,
                capturedPayment(AMOUNT_MINOR, "INR")
        );

        assertRefundRequired();
    }

    // ==========================================
    // 5. INCORRECT PAYMENT AMOUNT
    // ==========================================

    @Test
    void shouldRequireRefundForIncorrectAmount() {

        mockPaymentSession(
                OrderStatus.PENDING,
                PaymentStatus.CREATED
        );

        service.applyGatewayPayment(
                ORDER_ID,
                PAYMENT_ID,
                capturedPayment(100L, "INR")
        );

        assertRefundRequired();
    }

    // ==========================================
    // 6. INCORRECT PAYMENT CURRENCY
    // ==========================================

    @Test
    void shouldRequireRefundForIncorrectCurrency() {

        mockPaymentSession(
                OrderStatus.PENDING,
                PaymentStatus.CREATED
        );

        service.applyGatewayPayment(
                ORDER_ID,
                PAYMENT_ID,
                capturedPayment(AMOUNT_MINOR, "USD")
        );

        assertRefundRequired();
    }

    // ==========================================
    // 7. FAILED PAYMENT
    // ==========================================

    @Test
    void shouldNotConfirmOrderForFailedPayment() {

        mockPaymentSession(
                OrderStatus.PENDING,
                PaymentStatus.CREATED
        );

        var gatewayPayment =
                new PaymentGateway.GatewayPayment(
                        GATEWAY_PAYMENT_ID,
                        GATEWAY_ORDER_ID,
                        AMOUNT_MINOR,
                        "INR",
                        "failed",
                        false,
                        "card"
                );

        service.applyGatewayPayment(
                ORDER_ID,
                PAYMENT_ID,
                gatewayPayment
        );

        ArgumentCaptor<PaymentAttempt> captor =
                ArgumentCaptor.forClass(PaymentAttempt.class);

        verify(attemptRepository).save(
                captor.capture()
        );

        assertEquals(
                PaymentAttemptStatus.FAILED,
                captor.getValue().getStatus()
        );

        verifyNoInteractions(reservationService);

        verify(order, never())
                .setStatus(any(OrderStatus.class));

        verify(payment, never())
                .setStatus(any(PaymentStatus.class));
        // Duplicate capture must not generate another event
        verifyNoInteractions(outboxService);
    }

    // ==========================================
    // 8. AUTHORIZED BUT NOT CAPTURED
    // ==========================================

    @Test
    void shouldNotConfirmAuthorizedPayment() {

        mockPaymentSession(
                OrderStatus.PENDING,
                PaymentStatus.CREATED
        );

        var gatewayPayment =
                new PaymentGateway.GatewayPayment(
                        GATEWAY_PAYMENT_ID,
                        GATEWAY_ORDER_ID,
                        AMOUNT_MINOR,
                        "INR",
                        "authorized",
                        false,
                        "card"
                );

        service.applyGatewayPayment(
                ORDER_ID,
                PAYMENT_ID,
                gatewayPayment
        );

        ArgumentCaptor<PaymentAttempt> captor =
                ArgumentCaptor.forClass(PaymentAttempt.class);

        verify(attemptRepository).save(
                captor.capture()
        );

        assertEquals(
                PaymentAttemptStatus.AUTHORIZED,
                captor.getValue().getStatus()
        );

        verifyNoInteractions(reservationService);

        verify(order, never())
                .setStatus(any(OrderStatus.class));
        // Duplicate capture must not generate another event
        verifyNoInteractions(outboxService);
    }

    // ==========================================
    // 9. INCORRECT GATEWAY ORDER ID
    // ==========================================

    @Test
    void shouldRejectIncorrectGatewayOrderId() {

        mockPaymentSession(
                OrderStatus.PENDING,
                PaymentStatus.CREATED
        );

        var gatewayPayment =
                new PaymentGateway.GatewayPayment(
                        GATEWAY_PAYMENT_ID,
                        "order_invalid",
                        AMOUNT_MINOR,
                        "INR",
                        "captured",
                        true,
                        "card"
                );

        PaymentException exception = assertThrows(
                PaymentException.class,
                () -> service.applyGatewayPayment(
                        ORDER_ID,
                        PAYMENT_ID,
                        gatewayPayment
                )
        );

        assertEquals(
                "Gateway order mismatch",
                exception.getMessage()
        );

        verifyNoInteractions(reservationService);

        verifyNoInteractions(attemptRepository);
        // Duplicate capture must not generate another event
        verifyNoInteractions(outboxService);
    }

    // ==========================================
    // 10. UNAUTHORIZED PAYMENT ACCESS
    // ==========================================

    @Test
    void shouldRejectPaymentAccessByAnotherUser() {

        when(paymentRepository
                .findByIdAndOrderUserId(
                        PAYMENT_ID,
                        USER_ID
                ))
                .thenReturn(Optional.empty());

        PaymentException exception = assertThrows(
                PaymentException.class,
                () -> service.getPayment(
                        PAYMENT_ID,
                        USER_ID
                )
        );

        assertEquals(
                "Payment not found",
                exception.getMessage()
        );
    }

    // ==========================================
    // 11. ADDITIONAL CAPTURE AFTER CONFIRMATION
    // ==========================================

    @Test
    void shouldPreserveCompletedPaymentForAdditionalCapture() {

        mockPaymentSession(
                OrderStatus.CONFIRMED,
                PaymentStatus.COMPLETED
        );

        // A different gateway payment ID represents
        // another captured payment for the same session
        var gatewayPayment =
                new PaymentGateway.GatewayPayment(
                        "pay_additional",
                        GATEWAY_ORDER_ID,
                        AMOUNT_MINOR,
                        "INR",
                        "captured",
                        true,
                        "card"
                );

        service.applyGatewayPayment(
                ORDER_ID,
                PAYMENT_ID,
                gatewayPayment
        );

        ArgumentCaptor<PaymentAttempt> captor =
                ArgumentCaptor.forClass(PaymentAttempt.class);

        verify(attemptRepository).save(
                captor.capture()
        );

        assertEquals(
                PaymentAttemptStatus.REFUND_PENDING,
                captor.getValue().getStatus()
        );

        // Preserve the original successful payment
        verify(payment, never())
                .setStatus(PaymentStatus.REFUND_REQUIRED);

        verifyNoInteractions(reservationService);
        // Duplicate capture must not generate another event
        verifyNoInteractions(outboxService);
    }

    // ==========================================
    // HELPER METHODS
    // ==========================================

    private void mockPaymentSession(
            OrderStatus orderStatus,
            PaymentStatus paymentStatus
    ) {

        when(orderRepository
                .findForReservationUpdate(ORDER_ID))
                .thenReturn(Optional.of(order));

        when(paymentRepository.findById(PAYMENT_ID))
                .thenReturn(Optional.of(payment));

        when(order.getId()).thenReturn(ORDER_ID);

        when(payment.getOrder()).thenReturn(order);

        when(payment.getProviderOrderId())
                .thenReturn(GATEWAY_ORDER_ID);

        // Different test branches use different getters.
        // Lenient stubbing avoids unused-stub failures
        // for this common test fixture.

        lenient().when(order.getStatus())
                .thenReturn(orderStatus);

        lenient().when(payment.getId())
                .thenReturn(PAYMENT_ID);

        lenient().when(payment.getStatus())
                .thenReturn(paymentStatus);

        lenient().when(payment.getAmountMinor())
                .thenReturn(AMOUNT_MINOR);

        lenient().when(payment.getCurrency())
                .thenReturn("INR");

        lenient().when(properties.getKeyId())
                .thenReturn("rzp_test_dummy");
    }

    private void mockValidReservation() {

        when(reservation.getStatus())
                .thenReturn(ReservationStatus.RESERVED);

        when(reservation.getExpiresAt())
                .thenReturn(
                        Instant.now().plusSeconds(900)
                );

        when(reservationRepository
                .findByOrderIdOrderByIdAsc(ORDER_ID))
                .thenReturn(List.of(reservation));
    }

    private PaymentGateway.GatewayPayment capturedPayment(
            long amountMinor,
            String currency
    ) {

        return new PaymentGateway.GatewayPayment(
                GATEWAY_PAYMENT_ID,
                GATEWAY_ORDER_ID,
                amountMinor,
                currency,
                "captured",
                true,
                "netbanking"
        );
    }

    private void assertRefundRequired() {

        verify(payment).setStatus(
                PaymentStatus.REFUND_REQUIRED
        );

        ArgumentCaptor<PaymentAttempt> captor =
                ArgumentCaptor.forClass(PaymentAttempt.class);

        verify(attemptRepository).save(
                captor.capture()
        );

        assertEquals(
                PaymentAttemptStatus.REFUND_PENDING,
                captor.getValue().getStatus()
        );

        verifyNoInteractions(reservationService);

        verify(order, never())
                .setStatus(any(OrderStatus.class));
        // Duplicate capture must not generate another event
        verifyNoInteractions(outboxService);
    }
}
