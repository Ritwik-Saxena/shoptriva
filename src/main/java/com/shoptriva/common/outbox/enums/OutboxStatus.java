package com.shoptriva.common.outbox.enums;

public enum OutboxStatus {

    PENDING,

    PROCESSING,

    PUBLISHED,

    RETRY,

    FAILED
}
