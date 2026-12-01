package com.shoptriva.payment.service;

import com.shoptriva.common.exception.PaymentException;
import com.shoptriva.payment.entity.*;
import com.shoptriva.payment.gateway.PaymentGateway;
import com.shoptriva.payment.repository.PaymentRepository;
import com.shoptriva.payment.repository.PaymentWebhookEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
@RequiredArgsConstructor
public class WebhookTransactionService {

    private final PaymentWebhookEventRepository eventRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentTransactionService paymentTransactionService;

    // ==========================================
    // 1. REGISTER WEBHOOK EVENT
    // ==========================================

    // Persist the authenticated webhook event
    @Transactional
    public void registerEvent(
            String eventId,
            String eventType,
            String payload
    ) {

        // Prevent duplicate event registration
        if (eventRepository
                .findByProviderAndProviderEventId(
                        PaymentProvider.RAZORPAY,
                        eventId
                ).isPresent()) {

            return;
        }

        PaymentWebhookEvent event =
                PaymentWebhookEvent.builder()
                        .provider(PaymentProvider.RAZORPAY)
                        .providerEventId(eventId)
                        .eventType(eventType)
                        .payload(payload)
                        .processingStatus(
                                WebhookProcessingStatus.RECEIVED
                        )
                        .receivedAt(Instant.now())
                        .build();

        eventRepository.saveAndFlush(event);
    }

    // ==========================================
    // 2. PROCESS WEBHOOK EVENT
    // ==========================================

    // Apply payment changes and complete event atomically
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void processEvent(
            String eventId,
            PaymentGateway.GatewayPayment gatewayPayment
    ) {

        // Lock event to prevent concurrent duplicate processing
        PaymentWebhookEvent event = lockEvent(eventId);

        // Idempotent webhook processing
        if (isFinished(event)) {
            return;
        }

        event.setProcessingStatus(
                WebhookProcessingStatus.PROCESSING
        );

        event.setProcessingStartedAt(Instant.now());

        event.setAttemptCount(
                event.getAttemptCount() + 1
        );

        // UPDATED:
        // Retrieve only payment and order IDs.
        // Avoid loading a managed Payment entity
        // before acquiring the order-level lock.

        var paymentReference = paymentRepository
                .findPaymentReference(
                        PaymentProvider.RAZORPAY,
                        gatewayPayment.orderId()
                )
                .orElseThrow(() -> new PaymentException(
                        HttpStatus.CONFLICT,
                        "Gateway order not mapped to a local payment"
                ));

        // The payment transaction service acquires
        // the order lock before loading the Payment entity
        paymentTransactionService.applyGatewayPayment(
                paymentReference.getOrderId(),
                paymentReference.getPaymentId(),
                gatewayPayment
        );

        // Mark event as successfully processed
        event.setProcessingStatus(
                WebhookProcessingStatus.PROCESSED
        );

        event.setProcessedAt(Instant.now());

        event.setProcessingStartedAt(null);
        event.setLastError(null);
        event.setNextRetryAt(null);
    }

    // ==========================================
    // 3. IGNORE UNSUPPORTED EVENTS
    // ==========================================

    @Transactional
    public void ignoreEvent(String eventId) {

        PaymentWebhookEvent event = lockEvent(eventId);

        if (isFinished(event)) {
            return;
        }

        event.setProcessingStatus(
                WebhookProcessingStatus.IGNORED
        );

        event.setProcessedAt(Instant.now());
        event.setLastError(null);
    }

    // ==========================================
    // 4. RECORD PROCESSING FAILURE
    // ==========================================

    // Called in a separate transaction after processing fails
    @Transactional
    public void markFailed(String eventId) {

        PaymentWebhookEvent event = lockEvent(eventId);

        if (isFinished(event)) {
            return;
        }

        event.setProcessingStatus(
                WebhookProcessingStatus.FAILED
        );

        event.setAttemptCount(
                event.getAttemptCount() + 1
        );

        event.setLastError(
                "Webhook processing failed"
        );

        event.setProcessingStartedAt(null);
    }

    // ==========================================
    // 5. CHECK WHETHER EVENT IS PROCESSED
    // ==========================================

    @Transactional(readOnly = true)
    public boolean alreadyProcessed(String eventId) {

        return eventRepository
                .findByProviderAndProviderEventId(
                        PaymentProvider.RAZORPAY,
                        eventId
                )
                .map(this::isFinished)
                .orElse(false);
    }

    // ==========================================
    // 6. HELPER METHODS
    // ==========================================

    private PaymentWebhookEvent lockEvent(String eventId) {

        return eventRepository.findForUpdate(
                PaymentProvider.RAZORPAY,
                eventId
        ).orElseThrow(() -> new PaymentException(
                HttpStatus.NOT_FOUND,
                "Webhook event not found"
        ));
    }

    private boolean isFinished(PaymentWebhookEvent event) {

        return event.getProcessingStatus()
                == WebhookProcessingStatus.PROCESSED

                || event.getProcessingStatus()
                == WebhookProcessingStatus.IGNORED;
    }
}
