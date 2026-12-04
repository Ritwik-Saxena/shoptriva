package com.shoptriva.notification.consumer;

import com.shoptriva.notification.exception.InvalidEventException;
import com.shoptriva.notification.service.NotificationService;

import com.shoptriva.order.event.OrderConfirmedEvent;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.apache.kafka.clients.consumer.ConsumerRecord;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        name = "shoptriva.kafka.enabled",
        havingValue = "true"
)
public class OrderConfirmedConsumer {

    private final ObjectMapper objectMapper;

    private final NotificationService notificationService;

    // ==========================================
    // CONSUME ORDER CONFIRMATION EVENTS
    // ==========================================

    @KafkaListener(

            id = "order-confirmed-notification-listener",

            topics =
                    "${shoptriva.kafka.topics.order-confirmed}",

            groupId =
                    "${spring.kafka.consumer.group-id}",

            autoStartup =
                    "${shoptriva.kafka.consumer.enabled:false}",

            concurrency =
                    "${shoptriva.kafka.consumer.concurrency:1}"
    )
    public void consume(
            ConsumerRecord<String, String> record
    ) {

        OrderConfirmedEvent event =
                deserialize(record.value());

        validate(event, record.key());

        log.info(
                "Order confirmation event received. "
                        + "Event ID: {}, order ID: {}, "
                        + "partition: {}, offset: {}",

                event.eventId(),

                event.orderId(),

                record.partition(),

                record.offset()
        );

        // Database transaction executes in
        // a separate Spring-managed service.

        notificationService.processOrderConfirmed(
                event
        );

        // The database transaction has committed
        // when the service method returns.

        log.info(
                "Order confirmation event processed. "
                        + "Event ID: {}, order ID: {}",

                event.eventId(),

                event.orderId()
        );
    }

    // ==========================================
    // DESERIALIZE EVENT
    // ==========================================

    private OrderConfirmedEvent deserialize(
            String payload
    ) {

        if (payload == null || payload.isBlank()) {

            throw new InvalidEventException(
                    "Event payload is empty"
            );
        }

        try {

            return objectMapper.readValue(
                    payload,
                    OrderConfirmedEvent.class
            );

        } catch (Exception exception) {

            throw new InvalidEventException(
                    "Invalid order confirmation JSON",
                    exception
            );
        }
    }

    // ==========================================
    // VALIDATE EVENT CONTRACT
    // ==========================================

    private void validate(
            OrderConfirmedEvent event,
            String messageKey
    ) {

        if (event == null) {

            throw new InvalidEventException(
                    "Event cannot be null"
            );
        }

        if (event.eventId() == null
                || event.eventId().isBlank()) {

            throw new InvalidEventException(
                    "Event ID is required"
            );
        }

        try {

            String canonicalId =
                    UUID.fromString(event.eventId())
                            .toString();

            if (!canonicalId.equals(event.eventId())) {

                throw new IllegalArgumentException(
                        "Non-canonical UUID"
                );
            }

        } catch (IllegalArgumentException exception) {

            throw new InvalidEventException(
                    "Invalid event UUID",
                    exception
            );
        }

        if (!"ORDER_CONFIRMED".equals(
                event.eventType()
        )) {

            throw new InvalidEventException(
                    "Unsupported event type"
            );
        }

        if (event.schemaVersion() != 1) {

            throw new InvalidEventException(
                    "Unsupported event schema version"
            );
        }

        if (event.orderId() == null
                || event.orderId() <= 0) {

            throw new InvalidEventException(
                    "Invalid order ID"
            );
        }

        if (event.userId() == null
                || event.userId() <= 0) {

            throw new InvalidEventException(
                    "Invalid user ID"
            );
        }

        if (event.paymentId() == null
                || event.paymentId() <= 0) {

            throw new InvalidEventException(
                    "Invalid payment ID"
            );
        }

        if (event.amountMinor() == null
                || event.amountMinor() < 100) {

            throw new InvalidEventException(
                    "Invalid payment amount"
            );
        }

        if (!"INR".equals(event.currency())) {

            throw new InvalidEventException(
                    "Unsupported currency"
            );
        }

        if (!String.valueOf(event.orderId())
                .equals(messageKey)) {

            throw new InvalidEventException(
                    "Kafka message key does not match order ID"
            );
        }

        if (event.occurredAt() == null) {

            throw new InvalidEventException(
                    "Event timestamp is required"
            );
        }

        try {

            Instant.parse(event.occurredAt());

        } catch (Exception exception) {

            throw new InvalidEventException(
                    "Invalid event timestamp",
                    exception
            );
        }
    }
}
