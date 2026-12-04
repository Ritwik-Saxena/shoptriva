package com.shoptriva.common.outbox.dto;

public record ClaimedOutboxEvent(

        Long id,

        String eventId,

        Long aggregateId,

        String topic,

        String payload,

        String lockToken,

        int attemptCount

) {
}
