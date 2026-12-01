package com.shoptriva.payment.controller;

import com.shoptriva.payment.service.PaymentWebhookService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/webhooks")
@RequiredArgsConstructor
public class PaymentWebhookController {

    private final PaymentWebhookService webhookService;

    @PostMapping("/razorpay")
    public ResponseEntity<Void> handleRazorpayWebhook(

            @RequestHeader(
                    value = "X-Razorpay-Signature",
                    required = false
            ) String signature,

            @RequestHeader(
                    value = "X-Razorpay-Event-Id",
                    required = false
            ) String eventId,

            @RequestBody byte[] payload

    ) {

        webhookService.handleWebhook(
                payload,
                signature,
                eventId
        );

        return ResponseEntity.ok().build();
    }
}
