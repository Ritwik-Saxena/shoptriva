package com.shoptriva.common.outbox.publisher;

import com.shoptriva.common.outbox.dto.ClaimedOutboxEvent;
import com.shoptriva.common.outbox.service.OutboxTransactionService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        name = {
                "shoptriva.kafka.enabled",
                "shoptriva.outbox.publisher.enabled"
        },
        havingValue = "true"
)
public class OutboxPublisher {

    private final OutboxTransactionService
            transactionService;

    private final KafkaTemplate<String, String>
            kafkaTemplate;

    @Value("${shoptriva.outbox.publisher.batch-size:50}")
    private int batchSize;

    @Value("${shoptriva.outbox.publisher.send-timeout-seconds:20}")
    private long sendTimeoutSeconds;

    // ==========================================
    // 1. POLL AVAILABLE OUTBOX EVENTS
    // ==========================================

    @Scheduled(
            fixedDelayString =
                    "${shoptriva.outbox.publisher.poll-interval-ms:1000}"
    )
    public void publishPendingEvents() {

        for (int i = 0; i < batchSize; i++) {

            if (Thread.currentThread().isInterrupted()) {
                return;
            }

            try {

                Optional<ClaimedOutboxEvent> candidate =
                        transactionService.claimNextEvent();

                if (candidate.isEmpty()) {
                    break;
                }

                boolean published =
                        publishEvent(candidate.get());

                // End current polling cycle after a failure.
                // Avoid repeatedly contacting an unavailable broker.
                if (!published) {
                    break;
                }

            } catch (Exception exception) {

                log.error(
                        "Outbox polling failed",
                        exception
                );

                break;
            }
        }
    }

    // ==========================================
    // 2. PUBLISH EVENT TO KAFKA
    // ==========================================

    private boolean publishEvent(
            ClaimedOutboxEvent event
    ) {

        SendResult<String, String> result;

        try {

            // Order ID is used as the Kafka message key
            String messageKey =
                    String.valueOf(
                            event.aggregateId()
                    );

            // Wait for Kafka broker acknowledgement
            result = kafkaTemplate.send(

                    event.topic(),

                    messageKey,

                    event.payload()

            ).get(
                    sendTimeoutSeconds,
                    TimeUnit.SECONDS
            );

        } catch (InterruptedException exception) {

            // Preserve thread interruption.
            // The event can be recovered after its lease expires.
            Thread.currentThread().interrupt();

            log.warn(
                    "Outbox publication interrupted. Event ID: {}",
                    event.eventId()
            );

            return false;

        } catch (Exception exception) {

            handlePublicationFailure(
                    event,
                    exception
            );

            return false;
        }

        // Kafka has acknowledged the event.
        // Database status update uses a separate transaction.
        try {

            boolean updated =
                    transactionService.markPublished(

                            event.id(),

                            event.lockToken()
                    );

            if (!updated) {

                log.warn(
                        "Kafka acknowledged event but "
                                + "worker ownership changed. Event ID: {}",
                        event.eventId()
                );

                return false;
            }

            log.info(
                    "Outbox event published. "
                            + "Event ID: {}, topic: {}, "
                            + "partition: {}, offset: {}, attempt: {}",

                    event.eventId(),

                    event.topic(),

                    result.getRecordMetadata().partition(),

                    result.getRecordMetadata().offset(),

                    event.attemptCount()
            );

            return true;

        } catch (Exception exception) {

            // Kafka publication may already have succeeded.
            // Leave the event recoverable through its lease.
            log.error(
                    "Kafka acknowledged event but database "
                            + "status update failed. Event ID: {}",
                    event.eventId(),
                    exception
            );

            return false;
        }
    }

    // ==========================================
    // 3. HANDLE PUBLICATION FAILURE
    // ==========================================

    private void handlePublicationFailure(

            ClaimedOutboxEvent event,

            Exception exception
    ) {

        log.warn(
                "Kafka publication failed. "
                        + "Event ID: {}, attempt: {}, error: {}",

                event.eventId(),

                event.attemptCount(),

                exception.getClass().getSimpleName()
        );

        try {

            transactionService.markFailed(

                    event.id(),

                    event.lockToken(),

                    exception.getClass().getSimpleName()
            );

        } catch (Exception databaseException) {

            // If the database is unavailable, the existing
            // worker lease allows the event to be recovered.
            log.error(
                    "Unable to update outbox failure status. "
                            + "Event ID: {}",
                    event.eventId(),
                    databaseException
            );
        }
    }
}
