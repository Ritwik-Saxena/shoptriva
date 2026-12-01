package com.shoptriva.payment.service;

import com.shoptriva.common.exception.PaymentException;
import com.shoptriva.payment.entity.PaymentProvider;
import com.shoptriva.payment.gateway.PaymentGateway;
import com.shoptriva.payment.repository.PaymentWebhookEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentWebhookService {

    private final PaymentGateway paymentGateway;
    private final ObjectMapper objectMapper;
    private final WebhookTransactionService transactionService;
    private final PaymentWebhookEventRepository eventRepository;

    private static final Set<String> SUPPORTED_EVENTS =
            Set.of(
                    "payment.captured",
                    "payment.failed",
                    "payment.authorized"
            );

    public void handleWebhook(
            byte[] payload,
            String signature,
            String eventId
    ) {

        // STEP 1: Validate request
        if (eventId == null
                || eventId.isBlank()
                || eventId.length() > 150) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid webhook event ID"
            );
        }

        if (payload == null
                || payload.length == 0
                || payload.length > 256 * 1024) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid webhook payload"
            );
        }

        // STEP 2: Verify original request bytes
        if (!paymentGateway.verifyWebhookSignature(
                payload,
                signature
        )) {

            throw new PaymentException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid webhook signature"
            );
        }

        // STEP 3: Skip processed events
        if (transactionService.alreadyProcessed(eventId)) {
            return;
        }

        // STEP 4: Parse authenticated event
        JsonNode root;

        try {

            root = objectMapper.readTree(payload);

        } catch (Exception ex) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid webhook JSON"
            );
        }

        String eventType = root.path("event").asText();

        if (eventType.isBlank() || eventType.length() > 100) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid webhook event type"
            );
        }

        String providerPaymentId = root
                .path("payload")
                .path("payment")
                .path("entity")
                .path("id")
                .asText();

        // Store only the information necessary for processing
        var sanitizedPayload =
                objectMapper.createObjectNode();

        sanitizedPayload.put("event", eventType);

        if (SUPPORTED_EVENTS.contains(eventType)) {

            if (providerPaymentId.isBlank()
                    || providerPaymentId.length() > 100) {

                throw new PaymentException(
                        HttpStatus.BAD_REQUEST,
                        "Invalid gateway payment ID"
                );
            }

            sanitizedPayload.put(
                    "paymentId",
                    providerPaymentId
            );
        }

        // STEP 5: Persist event
        try {

            transactionService.registerEvent(
                    eventId,
                    eventType,
                    sanitizedPayload.toString()
            );

        } catch (DataIntegrityViolationException ex) {

            // Another request may have registered the same event
            boolean exists = eventRepository
                    .findByProviderAndProviderEventId(
                            PaymentProvider.RAZORPAY,
                            eventId
                    ).isPresent();

            if (!exists) {
                throw ex;
            }
        }

        // STEP 6: Ignore unsupported events
        if (!SUPPORTED_EVENTS.contains(eventType)) {

            transactionService.ignoreEvent(eventId);

            return;
        }

        // STEP 7: Fetch trusted payment information
        try {

            var gatewayPayment =
                    paymentGateway.fetchPayment(
                            providerPaymentId
                    );

            if (!providerPaymentId.equals(
                    gatewayPayment.id()
            )) {

                throw new PaymentException(
                        HttpStatus.BAD_REQUEST,
                        "Gateway payment ID mismatch"
                );
            }

            // STEP 8: Apply payment transaction
            transactionService.processEvent(
                    eventId,
                    gatewayPayment
            );

        } catch (RuntimeException ex) {

            transactionService.markFailed(eventId);

            log.warn(
                    "Failed to process Razorpay webhook event",
                    ex
            );

            // Return unsuccessful HTTP status so delivery can retry
            throw new PaymentException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Webhook processing failed"
            );
        }
    }
}
