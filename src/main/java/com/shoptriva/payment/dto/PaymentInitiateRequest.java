package com.shoptriva.payment.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record PaymentInitiateRequest(

        @NotNull(message = "Order ID is required")
        @Positive(message = "Order ID must be positive")
        Long orderId

) {}
