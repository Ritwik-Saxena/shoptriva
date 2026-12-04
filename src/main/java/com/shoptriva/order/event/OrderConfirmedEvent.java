package com.shoptriva.order.event;

public record OrderConfirmedEvent(

        String eventId,

        String eventType,

        int schemaVersion,

        Long orderId,

        Long userId,

        Long paymentId,

        Long amountMinor,

        String currency,

        String occurredAt

) {
}
