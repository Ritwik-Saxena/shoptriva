package com.shoptriva.payment.service;

import com.shoptriva.payment.dto.PaymentResponse;
import com.shoptriva.payment.dto.PaymentVerifyRequest;

public interface PaymentService {

    PaymentResponse initiatePayment(
            Long orderId,
            String idempotencyKey
    );

    PaymentResponse verifyPayment(
            PaymentVerifyRequest request
    );

    PaymentResponse getPayment(
            Long paymentId
    );
}
