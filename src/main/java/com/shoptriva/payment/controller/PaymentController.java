package com.shoptriva.payment.controller;

import com.shoptriva.payment.dto.PaymentInitiateRequest;
import com.shoptriva.payment.dto.PaymentResponse;
import com.shoptriva.payment.dto.PaymentVerifyRequest;
import com.shoptriva.payment.service.PaymentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;

    @PostMapping("/initiate")
    public PaymentResponse initiatePayment(

            @RequestHeader(
                    value = "Idempotency-Key",
                    required = false
            ) String idempotencyKey,

            @Valid @RequestBody
            PaymentInitiateRequest request

    ) {

        return paymentService.initiatePayment(
                request.orderId(),
                idempotencyKey
        );
    }

    @PostMapping("/verify")
    public PaymentResponse verifyPayment(
            @Valid @RequestBody
            PaymentVerifyRequest request
    ) {

        return paymentService.verifyPayment(request);
    }

    @GetMapping("/{paymentId}")
    public PaymentResponse getPayment(
            @PathVariable Long paymentId
    ) {

        return paymentService.getPayment(paymentId);
    }
}
