package com.shoptriva.payment.entity;

import com.shoptriva.common.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

@Entity
@Table(
        name = "payment_webhook_events",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_webhook_provider_event",
                        columnNames = {
                                "provider",
                                "provider_event_id"
                        }
                )
        },
        indexes = {
                @Index(
                        name = "idx_webhook_status_retry",
                        columnList = "processing_status,next_retry_at"
                ),
                @Index(
                        name = "idx_webhook_status_processing",
                        columnList = "processing_status,processing_started_at"
                )
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PaymentWebhookEvent extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Gateway that generated this event
    @Enumerated(EnumType.STRING)
    @Column(
            nullable = false,
            length = 30,
            updatable = false
    )
    private PaymentProvider provider;

    // Unique event identifier provided by the gateway
    @Column(
            name = "provider_event_id",
            nullable = false,
            length = 150,
            updatable = false
    )
    private String providerEventId;

    // Example: payment.captured or payment.failed
    @Column(
            name = "event_type",
            nullable = false,
            length = 100,
            updatable = false
    )
    private String eventType;

    // Sanitized event data required for processing and retries
    @Lob
    @Column(
            nullable = false,
            updatable = false,
            columnDefinition = "LONGTEXT"
    )
    private String payload;

    // Internal processing lifecycle
    @Enumerated(EnumType.STRING)
    @Column(
            name = "processing_status",
            nullable = false,
            length = 30
    )
    @Builder.Default
    private WebhookProcessingStatus processingStatus =
            WebhookProcessingStatus.RECEIVED;

    // Number of processing attempts
    @Column(
            name = "attempt_count",
            nullable = false
    )
    @Builder.Default
    private Integer attemptCount = 0;

    // When this event was received by ShopTriva
    @Column(
            name = "received_at",
            nullable = false,
            updatable = false
    )
    private Instant receivedAt;

    // When the current processing attempt started
    @Column(name = "processing_started_at")
    private Instant processingStartedAt;

    // Earliest time at which processing can be retried
    @Column(name = "next_retry_at")
    private Instant nextRetryAt;

    // When the event reached a successful terminal state
    @Column(name = "processed_at")
    private Instant processedAt;

    // Sanitized description of the latest processing error
    @Column(
            name = "last_error",
            length = 1000
    )
    private String lastError;

    // Prevents conflicting concurrent updates
    @Version
    private Long version;
}
