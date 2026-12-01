package com.shoptriva.payment.entity;

public enum PaymentStatus {

    INITIATING,       // Local payment session created

    CREATED,          // Gateway order created successfully

    UNKNOWN,          // Gateway request outcome uncertain

    COMPLETED,        // Captured payment applied to order

    FAILED,           // Definitive session creation failure

    EXPIRED,          // Reservation window expired

    REFUND_REQUIRED   // Captured payment cannot be applied
}
