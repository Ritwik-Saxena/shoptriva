package com.shoptriva.common.outbox.service;

import com.shoptriva.common.outbox.entity.OutboxEvent;
import com.shoptriva.common.outbox.enums.OutboxStatus;
import com.shoptriva.common.outbox.repository.OutboxEventRepository;

import com.shoptriva.order.entity.Order;
import com.shoptriva.order.entity.OrderStatus;
import com.shoptriva.order.event.OrderConfirmedEvent;

import com.shoptriva.payment.entity.Payment;
import com.shoptriva.payment.entity.PaymentStatus;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OutboxService {

    private static final String AGGREGATE_TYPE =
            "ORDER";

    private static final String EVENT_TYPE =
            "ORDER_CONFIRMED";

    private static final int SCHEMA_VERSION = 1;

    private final OutboxEventRepository outboxRepository;

    private final ObjectMapper objectMapper;

    @Value("${shoptriva.kafka.topics.order-confirmed}")
    private String orderConfirmedTopic;

    // ==========================================
    // CREATE ORDER CONFIRMED EVENT
    // ==========================================

    @Transactional(
            propagation = Propagation.MANDATORY
    )
    public void recordOrderConfirmed(
            Order order,
            Payment payment
    ) {

        // Prevent creation of invalid business events
        if (order.getStatus() != OrderStatus.CONFIRMED
                || payment.getStatus()
                != PaymentStatus.COMPLETED) {

            throw new IllegalStateException(
                    "Cannot create event for an "
                            + "unconfirmed order or incomplete payment"
            );
        }

        // Ensure payment belongs to this order
        if (!order.getId().equals(
                payment.getOrder().getId()
        )) {

            throw new IllegalStateException(
                    "Order and payment mismatch"
            );
        }

        // Caller holds the existing pessimistic order lock
        boolean eventExists = outboxRepository
                .existsByAggregateTypeAndAggregateIdAndEventType(
                        AGGREGATE_TYPE,
                        order.getId(),
                        EVENT_TYPE
                );

        if (eventExists) {
            return;
        }

        String eventId =
                UUID.randomUUID().toString();

        Instant occurredAt =
                Instant.now();

        OrderConfirmedEvent domainEvent =
                new OrderConfirmedEvent(

                        eventId,

                        EVENT_TYPE,

                        SCHEMA_VERSION,

                        order.getId(),

                        order.getUser().getId(),

                        payment.getId(),

                        payment.getAmountMinor(),

                        payment.getCurrency(),

                        occurredAt.toString()
                );

        String payload;

        try {

            payload = objectMapper
                    .writeValueAsString(domainEvent);

        } catch (Exception exception) {

            // Do not commit payment confirmation without
            // successfully persisting its domain event
            throw new IllegalStateException(
                    "Failed to serialize order confirmed event",
                    exception
            );
        }

        OutboxEvent outboxEvent =
                OutboxEvent.builder()

                        .eventId(eventId)

                        .aggregateType(AGGREGATE_TYPE)

                        .aggregateId(order.getId())

                        .eventType(EVENT_TYPE)

                        .topic(orderConfirmedTopic)

                        .payload(payload)

                        .status(OutboxStatus.PENDING)

                        .attemptCount(0)

                        .nextAttemptAt(
                                LocalDateTime.ofInstant(
                                        occurredAt,
                                        ZoneOffset.UTC
                                )
                        )

                        .build();

        // Participates in the existing payment transaction
        outboxRepository.save(outboxEvent);
    }
}
