package com.shoptriva.payment.entity;

public enum WebhookProcessingStatus {

    RECEIVED,       // Event received and persisted

    PROCESSING,     // Event processing started

    PROCESSED,      // Event successfully processed

    FAILED,         // Processing failed

    IGNORED         // Valid event requiring no action
}
