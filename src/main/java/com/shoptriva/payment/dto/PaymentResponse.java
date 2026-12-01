package com.shoptriva.payment.dto;

import com.shoptriva.order.entity.OrderStatus;
import com.shoptriva.payment.entity.PaymentStatus;

public record PaymentResponse(

        Long paymentId,
        Long orderId,
        Long amountMinor,
        String currency,
        String providerOrderId,
        String keyId,
        PaymentStatus paymentStatus,
        OrderStatus orderStatus

) {}
