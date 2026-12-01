package com.shoptriva.payment.dto;

import jakarta.validation.constraints.*;

public record PaymentVerifyRequest(

        @NotNull
        @Positive
        Long paymentId,

        @NotBlank
        @Size(max = 100)
        String razorpayOrderId,

        @NotBlank
        @Size(max = 100)
        String razorpayPaymentId,

        @NotBlank
        @Pattern(regexp = "[a-fA-F0-9]{64}")
        String razorpaySignature

) {}
