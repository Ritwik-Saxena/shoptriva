package com.shoptriva.common.outbox.entity;

import com.shoptriva.common.entity.BaseEntity;
import com.shoptriva.common.outbox.enums.OutboxStatus;

import jakarta.persistence.*;

import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(
        name = "outbox_events",
        uniqueConstraints = {

                @UniqueConstraint(
                        name = "uk_outbox_event_id",
                        columnNames = "event_id"
                ),

                @UniqueConstraint(
                        name = "uk_outbox_aggregate_event",
                        columnNames = {
                                "aggregate_type",
                                "aggregate_id",
                                "event_type"
                        }
                )
        },

        indexes = {

                @Index(
                        name = "idx_outbox_polling",
                        columnList = "status,next_attempt_at,id"
                ),

                @Index(
                        name = "idx_outbox_lease",
                        columnList = "status,locked_until"
                )
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutboxEvent extends BaseEntity {

    @Id
    @GeneratedValue(
            strategy = GenerationType.IDENTITY
    )
    private Long id;

    // Globally unique domain event identifier
    @Column(
            name = "event_id",
            nullable = false,
            length = 36,
            updatable = false
    )
    private String eventId;

    // Entity responsible for generating the event
    @Column(
            name = "aggregate_type",
            nullable = false,
            length = 50,
            updatable = false
    )
    private String aggregateType;

    @Column(
            name = "aggregate_id",
            nullable = false,
            updatable = false
    )
    private Long aggregateId;

    // Business event type
    @Column(
            name = "event_type",
            nullable = false,
            length = 100,
            updatable = false
    )
    private String eventType;

    // Destination Kafka topic
    @Column(
            nullable = false,
            length = 200,
            updatable = false
    )
    private String topic;

    // Serialized JSON event
    @Column(
            nullable = false,
            columnDefinition = "TEXT",
            updatable = false
    )
    private String payload;

    // Current publication status
    @Enumerated(EnumType.STRING)
    @Column(
            nullable = false,
            length = 30
    )
    @Builder.Default
    private OutboxStatus status =
            OutboxStatus.PENDING;

    // Number of publication attempts
    @Column(
            name = "attempt_count",
            nullable = false
    )
    @Builder.Default
    private Integer attemptCount = 0;

    // Earliest time for the next attempt
    @Column(
            name = "next_attempt_at",
            nullable = false
    )
    private LocalDateTime nextAttemptAt;

    // Worker lease expiration
    @Column(name = "locked_until")
    private LocalDateTime lockedUntil;

    // Identifies the worker owning the event
    @Column(
            name = "lock_token",
            length = 36
    )
    private String lockToken;

    // Kafka acknowledgement timestamp
    @Column(name = "published_at")
    private LocalDateTime publishedAt;

    // Latest publication failure
    @Column(
            name = "last_error",
            length = 1000
    )
    private String lastError;
}
