package com.shoptriva.notification.entity;

import jakarta.persistence.*;

import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(
        name = "processed_events",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_processed_event_consumer",
                        columnNames = {
                                "event_id",
                                "consumer_name"
                        }
                )
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProcessedEvent {

    @Id
    @GeneratedValue(
            strategy = GenerationType.IDENTITY
    )
    private Long id;

    @Column(
            name = "event_id",
            nullable = false,
            length = 36,
            updatable = false
    )
    private String eventId;

    @Column(
            name = "consumer_name",
            nullable = false,
            length = 100,
            updatable = false
    )
    private String consumerName;

    @Column(
            name = "processed_at",
            nullable = false,
            updatable = false
    )
    private LocalDateTime processedAt;
}
