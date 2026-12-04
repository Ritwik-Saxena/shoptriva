package com.shoptriva.notification.service;

import com.shoptriva.notification.entity.Notification;
import com.shoptriva.notification.entity.ProcessedEvent;
import com.shoptriva.notification.enums.NotificationType;
import com.shoptriva.notification.repository.NotificationRepository;
import com.shoptriva.notification.repository.ProcessedEventRepository;

import com.shoptriva.order.event.OrderConfirmedEvent;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    public static final String CONSUMER_NAME =
            "shoptriva-notification-v1";

    private final NotificationRepository
            notificationRepository;

    private final ProcessedEventRepository
            processedEventRepository;

    // ==========================================
    // PROCESS ORDER CONFIRMATION EVENT
    // ==========================================

    @Transactional(
            isolation = Isolation.READ_COMMITTED
    )
    public void processOrderConfirmed(
            OrderConfirmedEvent event
    ) {

        // Fast path for an already processed event
        boolean alreadyProcessed =
                processedEventRepository
                        .existsByEventIdAndConsumerName(
                                event.eventId(),
                                CONSUMER_NAME
                        );

        if (alreadyProcessed) {

            log.info(
                    "Duplicate order confirmation ignored. "
                            + "Event ID: {}",
                    event.eventId()
            );

            return;
        }

        // Reserve the unique processing marker.
        // Database uniqueness prevents concurrent
        // consumers from processing the same event.

        ProcessedEvent processedEvent =
                ProcessedEvent.builder()

                        .eventId(event.eventId())

                        .consumerName(CONSUMER_NAME)

                        .processedAt(
                                LocalDateTime.now(
                                        ZoneOffset.UTC
                                )
                        )

                        .build();

        processedEventRepository.saveAndFlush(
                processedEvent
        );

        // Create the customer notification

        Notification notification =
                Notification.builder()

                        .eventId(event.eventId())

                        .userId(event.userId())

                        .orderId(event.orderId())

                        .type(
                                NotificationType.ORDER_CONFIRMED
                        )

                        .title("Order Confirmed")

                        .message(
                                "Your order #"
                                        + event.orderId()
                                        + " has been successfully "
                                        + "confirmed."
                        )

                        .read(false)

                        .build();

        notificationRepository.saveAndFlush(
                notification
        );

        // Both records commit together.
        // If notification creation fails,
        // the processed-event marker rolls back.

        log.debug(
                "Notification persisted within transaction. "
                        + "Event ID: {}, order ID: {}",
                event.eventId(),
                event.orderId()
        );
    }
}
