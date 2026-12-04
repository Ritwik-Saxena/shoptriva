package com.shoptriva.common.outbox.service;

import com.shoptriva.common.outbox.dto.ClaimedOutboxEvent;
import com.shoptriva.common.outbox.entity.OutboxEvent;
import com.shoptriva.common.outbox.enums.OutboxStatus;
import com.shoptriva.common.outbox.repository.OutboxEventRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class OutboxTransactionService {

    private final OutboxEventRepository outboxRepository;

    @Value("${shoptriva.outbox.publisher.lease-seconds:60}")
    private long leaseSeconds;

    @Value("${shoptriva.outbox.publisher.max-attempts:10}")
    private int maxAttempts;

    @Value("${shoptriva.outbox.publisher.initial-backoff-seconds:2}")
    private long initialBackoffSeconds;

    @Value("${shoptriva.outbox.publisher.max-backoff-seconds:300}")
    private long maxBackoffSeconds;

    // ==========================================
    // 1. CLAIM NEXT AVAILABLE EVENT
    // ==========================================

    @Transactional(
            propagation = Propagation.REQUIRES_NEW,
            isolation = Isolation.READ_COMMITTED
    )
    public Optional<ClaimedOutboxEvent> claimNextEvent() {

        LocalDateTime now = utcNow();

        Optional<OutboxEvent> candidate =
                outboxRepository
                        .findNextAvailableForUpdate(now);

        if (candidate.isEmpty()) {
            return Optional.empty();
        }

        OutboxEvent event = candidate.get();

        // Handles an abandoned final publication attempt
        if (event.getAttemptCount() >= maxAttempts) {

            event.setStatus(OutboxStatus.FAILED);

            event.setLastError(
                    "Maximum attempts exhausted; "
                            + "publication outcome may be unknown"
            );

            clearLease(event);

            log.error(
                    "Outbox attempts exhausted. Event ID: {}",
                    event.getEventId()
            );

            return Optional.empty();
        }

        // Generate a new ownership token for every claim
        String lockToken =
                UUID.randomUUID().toString();

        event.setStatus(OutboxStatus.PROCESSING);

        event.setAttemptCount(
                event.getAttemptCount() + 1
        );

        event.setLockToken(lockToken);

        event.setLockedUntil(
                now.plusSeconds(leaseSeconds)
        );

        return Optional.of(

                new ClaimedOutboxEvent(

                        event.getId(),

                        event.getEventId(),

                        event.getAggregateId(),

                        event.getTopic(),

                        event.getPayload(),

                        lockToken,

                        event.getAttemptCount()
                )
        );
    }

    // ==========================================
    // 2. MARK EVENT AS PUBLISHED
    // ==========================================

    @Transactional(
            propagation = Propagation.REQUIRES_NEW,
            isolation = Isolation.READ_COMMITTED
    )
    public boolean markPublished(
            Long id,
            String lockToken
    ) {

        Optional<OutboxEvent> candidate =
                outboxRepository.findByIdForUpdate(id);

        if (candidate.isEmpty()) {
            return false;
        }

        OutboxEvent event = candidate.get();

        // Prevent an outdated worker from modifying
        // an event claimed by another worker
        if (!isOwnedByWorker(event, lockToken)) {

            log.warn(
                    "Ignoring outdated publication update. ID: {}",
                    id
            );

            return false;
        }

        event.setStatus(OutboxStatus.PUBLISHED);

        event.setPublishedAt(utcNow());

        event.setLastError(null);

        clearLease(event);

        return true;
    }

    // ==========================================
    // 3. HANDLE PUBLICATION FAILURE
    // ==========================================

    @Transactional(
            propagation = Propagation.REQUIRES_NEW,
            isolation = Isolation.READ_COMMITTED
    )
    public boolean markFailed(
            Long id,
            String lockToken,
            String error
    ) {

        Optional<OutboxEvent> candidate =
                outboxRepository.findByIdForUpdate(id);

        if (candidate.isEmpty()) {
            return false;
        }

        OutboxEvent event = candidate.get();

        if (!isOwnedByWorker(event, lockToken)) {

            log.warn(
                    "Ignoring outdated failure update. ID: {}",
                    id
            );

            return false;
        }

        event.setLastError(
                truncateError(error)
        );

        clearLease(event);

        // Stop automatic retries once attempts are exhausted
        if (event.getAttemptCount() >= maxAttempts) {

            event.setStatus(OutboxStatus.FAILED);

            log.error(
                    "Outbox event permanently failed. "
                            + "Event ID: {}, attempts: {}",
                    event.getEventId(),
                    event.getAttemptCount()
            );

            return true;
        }

        long backoffSeconds =
                calculateBackoff(
                        event.getAttemptCount()
                );

        event.setStatus(OutboxStatus.RETRY);

        event.setNextAttemptAt(
                utcNow().plusSeconds(backoffSeconds)
        );

        log.warn(
                "Outbox retry scheduled. "
                        + "Event ID: {}, attempt: {}, delay: {}s",
                event.getEventId(),
                event.getAttemptCount(),
                backoffSeconds
        );

        return true;
    }

    // ==========================================
    // 4. OWNERSHIP VALIDATION
    // ==========================================

    private boolean isOwnedByWorker(
            OutboxEvent event,
            String lockToken
    ) {

        return lockToken != null

                && event.getStatus()
                == OutboxStatus.PROCESSING

                && Objects.equals(
                event.getLockToken(),
                lockToken
        );
    }

    // ==========================================
    // 5. EXPONENTIAL BACKOFF
    // ==========================================

    private long calculateBackoff(
            int attemptCount
    ) {

        int exponent = Math.min(
                Math.max(attemptCount - 1, 0),
                20
        );

        long delay =
                initialBackoffSeconds
                        * (1L << exponent);

        return Math.min(
                delay,
                maxBackoffSeconds
        );
    }

    // ==========================================
    // 6. HELPER METHODS
    // ==========================================

    private void clearLease(
            OutboxEvent event
    ) {

        event.setLockedUntil(null);

        event.setLockToken(null);
    }

    private LocalDateTime utcNow() {

        return LocalDateTime.now(
                ZoneOffset.UTC
        );
    }

    private String truncateError(
            String error
    ) {

        if (error == null) {
            return "Unknown publication error";
        }

        return error.length() <= 1000

                ? error

                : error.substring(0, 1000);
    }
}
