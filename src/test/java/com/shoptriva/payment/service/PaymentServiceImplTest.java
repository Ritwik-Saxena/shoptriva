package com.shoptriva.payment.service;

import com.shoptriva.auth.entity.User;
import com.shoptriva.auth.service.CurrentUserService;
import com.shoptriva.common.exception.PaymentException;
import com.shoptriva.common.exception.PaymentGatewayException;
import com.shoptriva.order.entity.OrderStatus;
import com.shoptriva.payment.dto.PaymentResponse;
import com.shoptriva.payment.dto.PaymentVerifyRequest;
import com.shoptriva.payment.entity.PaymentStatus;
import com.shoptriva.payment.gateway.PaymentGateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentServiceImplTest {

    @Mock
    private CurrentUserService currentUserService;

    @Mock
    private PaymentGateway paymentGateway;

    @Mock
    private PaymentTransactionService transactionService;

    @InjectMocks
    private PaymentServiceImpl service;

    private static final Long ORDER_ID = 1L;
    private static final Long PAYMENT_ID = 10L;
    private static final Long USER_ID = 100L;

    private static final long AMOUNT_MINOR = 999900L;

    private static final String GATEWAY_ORDER_ID =
            "order_test123";

    private static final String GATEWAY_PAYMENT_ID =
            "pay_test123";

    private static final String SIGNATURE =
            "a".repeat(64);

    private String idempotencyKey;

    @BeforeEach
    void setUp() {

        idempotencyKey = UUID.randomUUID().toString();
    }

    // ==========================================
    // 1. SUCCESSFUL PAYMENT INITIATION
    // ==========================================

    @Test
    void shouldInitiatePaymentSuccessfully() {

        mockCurrentUser();

        PaymentResponse initialResponse =
                paymentResponse(
                        PaymentStatus.INITIATING,
                        OrderStatus.PENDING,
                        null
                );

        PaymentResponse finalResponse =
                paymentResponse(
                        PaymentStatus.CREATED,
                        OrderStatus.PENDING,
                        GATEWAY_ORDER_ID
                );

        when(transactionService.preparePayment(
                ORDER_ID,
                USER_ID,
                idempotencyKey
        )).thenReturn(
                new PaymentTransactionService.InitiationResult(
                        initialResponse,
                        true
                )
        );

        var gatewayOrder =
                new PaymentGateway.GatewayOrder(
                        GATEWAY_ORDER_ID,
                        AMOUNT_MINOR,
                        "INR",
                        "shoptriva_" + PAYMENT_ID,
                        "created"
                );

        when(paymentGateway.createOrder(
                AMOUNT_MINOR,
                "INR",
                "shoptriva_" + PAYMENT_ID
        )).thenReturn(gatewayOrder);

        when(transactionService.completeInitiation(
                ORDER_ID,
                PAYMENT_ID,
                gatewayOrder
        )).thenReturn(finalResponse);

        PaymentResponse response =
                service.initiatePayment(
                        ORDER_ID,
                        idempotencyKey
                );

        assertEquals(
                PaymentStatus.CREATED,
                response.paymentStatus()
        );

        assertEquals(
                GATEWAY_ORDER_ID,
                response.providerOrderId()
        );

        verify(paymentGateway, times(1))
                .createOrder(
                        AMOUNT_MINOR,
                        "INR",
                        "shoptriva_" + PAYMENT_ID
                );
    }

    // ==========================================
    // 2. IDEMPOTENT PAYMENT INITIATION
    // ==========================================

    @Test
    void shouldReuseExistingPaymentSession() {

        mockCurrentUser();

        PaymentResponse existingResponse =
                paymentResponse(
                        PaymentStatus.CREATED,
                        OrderStatus.PENDING,
                        GATEWAY_ORDER_ID
                );

        when(transactionService.preparePayment(
                ORDER_ID,
                USER_ID,
                idempotencyKey
        )).thenReturn(
                new PaymentTransactionService.InitiationResult(
                        existingResponse,
                        false
                )
        );

        PaymentResponse response =
                service.initiatePayment(
                        ORDER_ID,
                        idempotencyKey
                );

        assertEquals(existingResponse, response);

        // No duplicate Razorpay order creation
        verifyNoInteractions(paymentGateway);
    }

    // ==========================================
    // 3. INVALID IDEMPOTENCY KEY
    // ==========================================

    @Test
    void shouldRejectInvalidIdempotencyKey() {

        PaymentException exception = assertThrows(
                PaymentException.class,
                () -> service.initiatePayment(
                        ORDER_ID,
                        "invalid-key"
                )
        );

        assertEquals(
                "Idempotency-Key must be a canonical UUID",
                exception.getMessage()
        );

        verifyNoInteractions(paymentGateway);

        verifyNoInteractions(transactionService);

        verifyNoInteractions(currentUserService);
    }

    // ==========================================
    // 4. UNCERTAIN GATEWAY FAILURE
    // ==========================================

    @Test
    void shouldRecordUncertainGatewayFailure() {

        mockCurrentUser();

        mockNewPaymentSession();

        PaymentGatewayException gatewayException =
                new PaymentGatewayException(
                        "Gateway timeout",
                        true
                );

        when(paymentGateway.createOrder(
                anyLong(),
                anyString(),
                anyString()
        )).thenThrow(gatewayException);

        assertThrows(
                PaymentGatewayException.class,
                () -> service.initiatePayment(
                        ORDER_ID,
                        idempotencyKey
                )
        );

        verify(transactionService).failInitiation(
                ORDER_ID,
                PAYMENT_ID,
                true
        );

        verify(transactionService, never())
                .completeInitiation(
                        anyLong(),
                        anyLong(),
                        any(PaymentGateway.GatewayOrder.class)
                );
    }

    // ==========================================
    // 5. DEFINITE GATEWAY FAILURE
    // ==========================================

    @Test
    void shouldRecordDefiniteGatewayFailure() {

        mockCurrentUser();

        mockNewPaymentSession();

        when(paymentGateway.createOrder(
                anyLong(),
                anyString(),
                anyString()
        )).thenThrow(
                new PaymentGatewayException(
                        "Missing gateway configuration",
                        false
                )
        );

        assertThrows(
                PaymentGatewayException.class,
                () -> service.initiatePayment(
                        ORDER_ID,
                        idempotencyKey
                )
        );

        verify(transactionService).failInitiation(
                ORDER_ID,
                PAYMENT_ID,
                false
        );
    }

    // ==========================================
    // 6. SUCCESSFUL PAYMENT VERIFICATION
    // ==========================================

    @Test
    void shouldVerifyPaymentSuccessfully() {

        mockCurrentUser();

        mockExistingPayment();

        var request = validVerificationRequest();

        when(paymentGateway.verifyPaymentSignature(
                GATEWAY_ORDER_ID,
                GATEWAY_PAYMENT_ID,
                SIGNATURE
        )).thenReturn(true);

        var gatewayPayment =
                new PaymentGateway.GatewayPayment(
                        GATEWAY_PAYMENT_ID,
                        GATEWAY_ORDER_ID,
                        AMOUNT_MINOR,
                        "INR",
                        "captured",
                        true,
                        "netbanking"
                );

        when(paymentGateway.fetchPayment(
                GATEWAY_PAYMENT_ID
        )).thenReturn(gatewayPayment);

        PaymentResponse completedResponse =
                paymentResponse(
                        PaymentStatus.COMPLETED,
                        OrderStatus.CONFIRMED,
                        GATEWAY_ORDER_ID
                );

        when(transactionService.applyGatewayPayment(
                ORDER_ID,
                PAYMENT_ID,
                gatewayPayment
        )).thenReturn(completedResponse);

        PaymentResponse response =
                service.verifyPayment(request);

        assertEquals(
                PaymentStatus.COMPLETED,
                response.paymentStatus()
        );

        assertEquals(
                OrderStatus.CONFIRMED,
                response.orderStatus()
        );

        verify(paymentGateway).fetchPayment(
                GATEWAY_PAYMENT_ID
        );
    }

    // ==========================================
    // 7. INVALID PAYMENT SIGNATURE
    // ==========================================

    @Test
    void shouldRejectInvalidSignature() {

        mockCurrentUser();

        mockExistingPayment();

        when(paymentGateway.verifyPaymentSignature(
                GATEWAY_ORDER_ID,
                GATEWAY_PAYMENT_ID,
                SIGNATURE
        )).thenReturn(false);

        PaymentException exception = assertThrows(
                PaymentException.class,
                () -> service.verifyPayment(
                        validVerificationRequest()
                )
        );

        assertEquals(
                "Invalid payment signature",
                exception.getMessage()
        );

        // Do not call Razorpay API after signature failure
        verify(paymentGateway, never())
                .fetchPayment(anyString());

        verify(transactionService, never())
                .applyGatewayPayment(
                        anyLong(),
                        anyLong(),
                        any(PaymentGateway.GatewayPayment.class)
                );
    }

    // ==========================================
    // 8. INCORRECT RAZORPAY ORDER ID
    // ==========================================

    @Test
    void shouldRejectIncorrectRazorpayOrderId() {

        mockCurrentUser();

        mockExistingPayment();

        var request = new PaymentVerifyRequest(
                PAYMENT_ID,
                "order_invalid",
                GATEWAY_PAYMENT_ID,
                SIGNATURE
        );

        PaymentException exception = assertThrows(
                PaymentException.class,
                () -> service.verifyPayment(request)
        );

        assertEquals(
                "Invalid Razorpay order ID",
                exception.getMessage()
        );

        verifyNoInteractions(paymentGateway);
    }

    // ==========================================
    // 9. INCORRECT FETCHED PAYMENT ID
    // ==========================================

    @Test
    void shouldRejectIncorrectFetchedPaymentId() {

        mockCurrentUser();

        mockExistingPayment();

        when(paymentGateway.verifyPaymentSignature(
                GATEWAY_ORDER_ID,
                GATEWAY_PAYMENT_ID,
                SIGNATURE
        )).thenReturn(true);

        var gatewayPayment =
                new PaymentGateway.GatewayPayment(
                        "pay_invalid",
                        GATEWAY_ORDER_ID,
                        AMOUNT_MINOR,
                        "INR",
                        "captured",
                        true,
                        "card"
                );

        when(paymentGateway.fetchPayment(
                GATEWAY_PAYMENT_ID
        )).thenReturn(gatewayPayment);

        PaymentException exception = assertThrows(
                PaymentException.class,
                () -> service.verifyPayment(
                        validVerificationRequest()
                )
        );

        assertEquals(
                "Invalid gateway payment details",
                exception.getMessage()
        );

        verify(transactionService, never())
                .applyGatewayPayment(
                        anyLong(),
                        anyLong(),
                        any(PaymentGateway.GatewayPayment.class)
                );
    }

    // ==========================================
    // 10. GET PAYMENT STATUS
    // ==========================================

    @Test
    void shouldReturnCurrentUserPayment() {

        mockCurrentUser();

        PaymentResponse expectedResponse =
                paymentResponse(
                        PaymentStatus.COMPLETED,
                        OrderStatus.CONFIRMED,
                        GATEWAY_ORDER_ID
                );

        when(transactionService.getPayment(
                PAYMENT_ID,
                USER_ID
        )).thenReturn(expectedResponse);

        PaymentResponse response =
                service.getPayment(PAYMENT_ID);

        assertEquals(expectedResponse, response);

        verify(transactionService).getPayment(
                PAYMENT_ID,
                USER_ID
        );

        verifyNoInteractions(paymentGateway);
    }

    // ==========================================
    // HELPER METHODS
    // ==========================================

    private void mockCurrentUser() {

        User user = mock(User.class);

        when(user.getId()).thenReturn(USER_ID);

        when(currentUserService.getCurrentUser())
                .thenReturn(user);
    }

    private void mockNewPaymentSession() {

        PaymentResponse response =
                paymentResponse(
                        PaymentStatus.INITIATING,
                        OrderStatus.PENDING,
                        null
                );

        when(transactionService.preparePayment(
                ORDER_ID,
                USER_ID,
                idempotencyKey
        )).thenReturn(
                new PaymentTransactionService.InitiationResult(
                        response,
                        true
                )
        );
    }

    private void mockExistingPayment() {

        when(transactionService.getPayment(
                PAYMENT_ID,
                USER_ID
        )).thenReturn(
                paymentResponse(
                        PaymentStatus.CREATED,
                        OrderStatus.PENDING,
                        GATEWAY_ORDER_ID
                )
        );
    }

    private PaymentVerifyRequest validVerificationRequest() {

        return new PaymentVerifyRequest(
                PAYMENT_ID,
                GATEWAY_ORDER_ID,
                GATEWAY_PAYMENT_ID,
                SIGNATURE
        );
    }

    private PaymentResponse paymentResponse(
            PaymentStatus paymentStatus,
            OrderStatus orderStatus,
            String providerOrderId
    ) {

        return new PaymentResponse(
                PAYMENT_ID,
                ORDER_ID,
                AMOUNT_MINOR,
                "INR",
                providerOrderId,
                "rzp_test_dummy",
                paymentStatus,
                orderStatus
        );
    }
}
