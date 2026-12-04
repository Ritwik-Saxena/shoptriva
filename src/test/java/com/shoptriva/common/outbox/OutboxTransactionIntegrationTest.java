package com.shoptriva.common.outbox;

import com.shoptriva.common.outbox.dto.ClaimedOutboxEvent;
import com.shoptriva.common.outbox.entity.OutboxEvent;
import com.shoptriva.common.outbox.enums.OutboxStatus;
import com.shoptriva.common.outbox.repository.OutboxEventRepository;
import com.shoptriva.common.outbox.service.OutboxTransactionService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {

        "spring.flyway.enabled=true",

        "spring.flyway.baseline-on-migrate=false",

        "spring.jpa.hibernate.ddl-auto=validate",

        "shoptriva.cache.enabled=false",

        "shoptriva.kafka.enabled=false",

        "shoptriva.kafka.consumer.enabled=false",

        "shoptriva.outbox.publisher.enabled=false",

        "shoptriva.reservation-expiry.enabled=false",

        "shoptriva.outbox.publisher.lease-seconds=60",

        "shoptriva.outbox.publisher.max-attempts=3",

        "shoptriva.outbox.publisher.initial-backoff-seconds=2",

        "shoptriva.outbox.publisher.max-backoff-seconds=300"
})
@ActiveProfiles("test")
@Testcontainers
@DirtiesContext(
        classMode = DirtiesContext.ClassMode.AFTER_CLASS
)
class OutboxTransactionIntegrationTest {

    @Container
    private static final MySQLContainer MYSQL =
            new MySQLContainer("mysql:8.0.36")

                    .withDatabaseName(
                            "shoptriva_outbox_test"
                    )

                    .withUsername("outbox_test")

                    .withPassword("outbox_test")

                    .withStartupTimeout(
                            Duration.ofMinutes(2)
                    );

    @DynamicPropertySource
    static void database(
            DynamicPropertyRegistry registry
    ) {

        registry.add(
                "spring.datasource.url",
                MYSQL::getJdbcUrl
        );

        registry.add(
                "spring.datasource.username",
                MYSQL::getUsername
        );

        registry.add(
                "spring.datasource.password",
                MYSQL::getPassword
        );

        registry.add(
                "spring.datasource.driver-class-name",
                MYSQL::getDriverClassName
        );

        registry.add(
                "spring.datasource.hikari.maximum-pool-size",
                () -> 6
        );
    }

    @Autowired
    private OutboxEventRepository repository;

    @Autowired
    private OutboxTransactionService transactionService;

    @BeforeEach
    void cleanDatabase() {

        repository.deleteAllInBatch();
    }

    // ==========================================
    // 1. CLAIM PENDING EVENT
    // ==========================================

    @Test
    void shouldClaimPendingEvent() {

        OutboxEvent event =
                createPendingEvent(1L);

        ClaimedOutboxEvent claimed =
                transactionService
                        .claimNextEvent()
                        .orElseThrow();

        assertThat(claimed.id())
                .isEqualTo(event.getId());

        assertThat(claimed.attemptCount())
                .isEqualTo(1);

        assertThat(claimed.lockToken())
                .isNotBlank();

        OutboxEvent stored =
                findEvent(event.getId());

        assertThat(stored.getStatus())
                .isEqualTo(OutboxStatus.PROCESSING);

        assertThat(stored.getLockedUntil())
                .isAfter(utcNow());

        assertThat(stored.getLockToken())
                .isEqualTo(claimed.lockToken());
    }

    // ==========================================
    // 2. EMPTY OUTBOX
    // ==========================================

    @Test
    void shouldReturnEmptyWhenNoEventsExist() {

        assertThat(
                transactionService.claimNextEvent()
        ).isEmpty();
    }

    // ==========================================
    // 3. SUCCESSFUL PUBLICATION
    // ==========================================

    @Test
    void shouldMarkEventAsPublished() {

        OutboxEvent event =
                createPendingEvent(2L);

        ClaimedOutboxEvent claimed =
                transactionService
                        .claimNextEvent()
                        .orElseThrow();

        boolean updated =
                transactionService.markPublished(
                        claimed.id(),
                        claimed.lockToken()
                );

        assertThat(updated).isTrue();

        OutboxEvent stored =
                findEvent(event.getId());

        assertThat(stored.getStatus())
                .isEqualTo(OutboxStatus.PUBLISHED);

        assertThat(stored.getPublishedAt())
                .isNotNull();

        assertThat(stored.getLockedUntil())
                .isNull();

        assertThat(stored.getLockToken())
                .isNull();

        assertThat(stored.getLastError())
                .isNull();
    }

    // ==========================================
    // 4. FAILED PUBLICATION
    // ==========================================

    @Test
    void shouldScheduleRetryAfterFailure() {

        OutboxEvent event =
                createPendingEvent(3L);

        ClaimedOutboxEvent claimed =
                transactionService
                        .claimNextEvent()
                        .orElseThrow();

        LocalDateTime beforeFailure =
                utcNow();

        boolean updated =
                transactionService.markFailed(
                        claimed.id(),
                        claimed.lockToken(),
                        "Kafka unavailable"
                );

        assertThat(updated).isTrue();

        OutboxEvent stored =
                findEvent(event.getId());

        assertThat(stored.getStatus())
                .isEqualTo(OutboxStatus.RETRY);

        assertThat(stored.getAttemptCount())
                .isEqualTo(1);

        assertThat(stored.getNextAttemptAt())
                .isAfterOrEqualTo(
                        beforeFailure.plusSeconds(2)
                                .minusNanos(1000)
                );

        assertThat(stored.getLastError())
                .isEqualTo("Kafka unavailable");

        assertThat(stored.getLockToken())
                .isNull();
    }

    // ==========================================
    // 5. MAXIMUM RETRIES EXHAUSTED
    // ==========================================

    @Test
    void shouldMarkEventAsFailedAfterMaximumAttempts() {

        OutboxEvent event =
                createPendingEvent(4L);

        for (int attempt = 1; attempt <= 3; attempt++) {

            ClaimedOutboxEvent claimed =
                    transactionService
                            .claimNextEvent()
                            .orElseThrow();

            assertThat(claimed.attemptCount())
                    .isEqualTo(attempt);

            transactionService.markFailed(
                    claimed.id(),
                    claimed.lockToken(),
                    "Broker unavailable"
            );

            if (attempt < 3) {

                OutboxEvent retry =
                        findEvent(event.getId());

                retry.setNextAttemptAt(
                        utcNow().minusSeconds(1)
                );

                repository.saveAndFlush(retry);
            }
        }

        OutboxEvent stored =
                findEvent(event.getId());

        assertThat(stored.getStatus())
                .isEqualTo(OutboxStatus.FAILED);

        assertThat(stored.getAttemptCount())
                .isEqualTo(3);

        assertThat(
                transactionService.claimNextEvent()
        ).isEmpty();
    }

    // ==========================================
    // 6. EXPIRED WORKER LEASE
    // ==========================================

    @Test
    void shouldReclaimEventAfterLeaseExpires() {

        OutboxEvent event =
                createPendingEvent(5L);

        ClaimedOutboxEvent firstClaim =
                transactionService
                        .claimNextEvent()
                        .orElseThrow();

        OutboxEvent abandoned =
                findEvent(event.getId());

        abandoned.setLockedUntil(
                utcNow().minusSeconds(1)
        );

        repository.saveAndFlush(abandoned);

        ClaimedOutboxEvent secondClaim =
                transactionService
                        .claimNextEvent()
                        .orElseThrow();

        assertThat(secondClaim.id())
                .isEqualTo(firstClaim.id());

        assertThat(secondClaim.lockToken())
                .isNotEqualTo(firstClaim.lockToken());

        assertThat(secondClaim.attemptCount())
                .isEqualTo(2);
    }

    // ==========================================
    // 7. OUTDATED WORKER CANNOT MARK PUBLISHED
    // ==========================================

    @Test
    void shouldRejectOutdatedWorkerPublication() {

        OutboxEvent event =
                createPendingEvent(6L);

        ClaimedOutboxEvent firstClaim =
                transactionService
                        .claimNextEvent()
                        .orElseThrow();

        OutboxEvent abandoned =
                findEvent(event.getId());

        abandoned.setLockedUntil(
                utcNow().minusSeconds(1)
        );

        repository.saveAndFlush(abandoned);

        ClaimedOutboxEvent secondClaim =
                transactionService
                        .claimNextEvent()
                        .orElseThrow();

        boolean staleUpdate =
                transactionService.markPublished(
                        firstClaim.id(),
                        firstClaim.lockToken()
                );

        assertThat(staleUpdate).isFalse();

        OutboxEvent stored =
                findEvent(event.getId());

        assertThat(stored.getStatus())
                .isEqualTo(OutboxStatus.PROCESSING);

        assertThat(stored.getLockToken())
                .isEqualTo(secondClaim.lockToken());

        assertThat(
                transactionService.markPublished(
                        secondClaim.id(),
                        secondClaim.lockToken()
                )
        ).isTrue();
    }

    // ==========================================
    // 8. OUTDATED WORKER CANNOT MARK FAILED
    // ==========================================

    @Test
    void shouldRejectOutdatedWorkerFailure() {

        OutboxEvent event =
                createPendingEvent(7L);

        ClaimedOutboxEvent firstClaim =
                transactionService
                        .claimNextEvent()
                        .orElseThrow();

        OutboxEvent abandoned =
                findEvent(event.getId());

        abandoned.setLockedUntil(
                utcNow().minusSeconds(1)
        );

        repository.saveAndFlush(abandoned);

        ClaimedOutboxEvent secondClaim =
                transactionService
                        .claimNextEvent()
                        .orElseThrow();

        boolean staleUpdate =
                transactionService.markFailed(
                        firstClaim.id(),
                        firstClaim.lockToken(),
                        "Old worker failure"
                );

        assertThat(staleUpdate)
                .isFalse();

        OutboxEvent stored =
                findEvent(event.getId());

        assertThat(stored.getStatus())
                .isEqualTo(OutboxStatus.PROCESSING);

        assertThat(stored.getLockToken())
                .isEqualTo(secondClaim.lockToken());
    }

    // ==========================================
    // 9. CONCURRENT WORKERS
    // ==========================================

    @Test
    void shouldAllowOnlyOneWorkerToClaimSameEvent()
            throws Exception {

        createPendingEvent(8L);

        ExecutorService executor =
                Executors.newFixedThreadPool(2);

        CountDownLatch ready =
                new CountDownLatch(2);

        CountDownLatch start =
                new CountDownLatch(1);

        try {

            Future<Optional<ClaimedOutboxEvent>> first =
                    executor.submit(() -> {

                        ready.countDown();

                        if (!start.await(
                                10,
                                TimeUnit.SECONDS
                        )) {
                            throw new IllegalStateException(
                                    "Worker start timed out"
                            );
                        }

                        return transactionService
                                .claimNextEvent();
                    });

            Future<Optional<ClaimedOutboxEvent>> second =
                    executor.submit(() -> {

                        ready.countDown();

                        if (!start.await(
                                10,
                                TimeUnit.SECONDS
                        )) {
                            throw new IllegalStateException(
                                    "Worker start timed out"
                            );
                        }

                        return transactionService
                                .claimNextEvent();
                    });

            assertThat(
                    ready.await(
                            10,
                            TimeUnit.SECONDS
                    )
            ).isTrue();

            start.countDown();

            var results = List.of(

                    first.get(
                            15,
                            TimeUnit.SECONDS
                    ),

                    second.get(
                            15,
                            TimeUnit.SECONDS
                    )
            );

            long successfulClaims =
                    results.stream()
                            .filter(Optional::isPresent)
                            .count();

            assertThat(successfulClaims)
                    .isEqualTo(1);

            assertThat(
                    repository.countByStatus(
                            OutboxStatus.PROCESSING
                    )
            ).isEqualTo(1);

        } finally {

            executor.shutdownNow();

            executor.awaitTermination(
                    15,
                    TimeUnit.SECONDS
            );
        }
    }

    // ==========================================
    // 10. RETRY TIME NOT REACHED
    // ==========================================

    @Test
    void shouldNotClaimEventBeforeRetryTime() {

        OutboxEvent event =
                createPendingEvent(9L);

        event.setStatus(
                OutboxStatus.RETRY
        );

        event.setNextAttemptAt(
                utcNow().plusMinutes(10)
        );

        repository.saveAndFlush(event);

        assertThat(
                transactionService.claimNextEvent()
        ).isEmpty();
    }

    // ==========================================
    // 11. PUBLISHED EVENTS CANNOT BE RECLAIMED
    // ==========================================

    @Test
    void shouldNotClaimAlreadyPublishedEvent() {

        createPendingEvent(10L);

        ClaimedOutboxEvent claimed =
                transactionService
                        .claimNextEvent()
                        .orElseThrow();

        transactionService.markPublished(
                claimed.id(),
                claimed.lockToken()
        );

        assertThat(
                transactionService.claimNextEvent()
        ).isEmpty();
    }

    // ==========================================
    // 12. ACTIVE LEASE CANNOT BE RECLAIMED
    // ==========================================

    @Test
    void shouldNotReclaimEventWithActiveLease() {

        createPendingEvent(11L);

        transactionService
                .claimNextEvent()
                .orElseThrow();

        assertThat(
                transactionService.claimNextEvent()
        ).isEmpty();
    }

    // ==========================================
    // 13. EXPONENTIAL BACKOFF
    // ==========================================

    @Test
    void shouldIncreaseRetryDelayExponentially() {

        OutboxEvent event =
                createPendingEvent(12L);

        ClaimedOutboxEvent first =
                transactionService
                        .claimNextEvent()
                        .orElseThrow();

        transactionService.markFailed(
                first.id(),
                first.lockToken(),
                "First failure"
        );

        OutboxEvent retry =
                findEvent(event.getId());

        retry.setNextAttemptAt(
                utcNow().minusSeconds(1)
        );

        repository.saveAndFlush(retry);

        ClaimedOutboxEvent second =
                transactionService
                        .claimNextEvent()
                        .orElseThrow();

        LocalDateTime beforeFailure =
                utcNow();

        transactionService.markFailed(
                second.id(),
                second.lockToken(),
                "Second failure"
        );

        OutboxEvent stored =
                findEvent(event.getId());

        assertThat(stored.getAttemptCount())
                .isEqualTo(2);

        assertThat(stored.getNextAttemptAt())
                .isAfterOrEqualTo(
                        beforeFailure.plusSeconds(4)
                                .minusNanos(1000)
                );

        assertThat(stored.getStatus())
                .isEqualTo(OutboxStatus.RETRY);
    }

    // ==========================================
    // HELPER METHODS
    // ==========================================

    private OutboxEvent createPendingEvent(
            Long aggregateId
    ) {

        String eventId =
                UUID.randomUUID().toString();

        OutboxEvent event =
                OutboxEvent.builder()

                        .eventId(eventId)

                        .aggregateType("ORDER")

                        .aggregateId(aggregateId)

                        .eventType("ORDER_CONFIRMED")

                        .topic(
                                "shoptriva.order.confirmed.v1"
                        )

                        .payload(
                                "{\"eventId\":\""
                                        + eventId
                                        + "\"}"
                        )

                        .status(
                                OutboxStatus.PENDING
                        )

                        .attemptCount(0)

                        .nextAttemptAt(
                                utcNow().minusSeconds(1)
                        )

                        .build();

        return repository.saveAndFlush(event);
    }

    private OutboxEvent findEvent(Long id) {

        return repository
                .findById(id)
                .orElseThrow();
    }

    private LocalDateTime utcNow() {

        return LocalDateTime.now(
                ZoneOffset.UTC
        );
    }
}
