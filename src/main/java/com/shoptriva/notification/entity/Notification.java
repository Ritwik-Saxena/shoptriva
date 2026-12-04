package com.shoptriva.notification.entity;

import com.shoptriva.common.entity.BaseEntity;
import com.shoptriva.notification.enums.NotificationType;

import jakarta.persistence.*;

import lombok.*;

@Entity
@Table(
        name = "notifications",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_notification_event_id",
                        columnNames = "event_id"
                )
        },
        indexes = {
                @Index(
                        name = "idx_notification_user_created",
                        columnList = "user_id,created_at"
                ),
                @Index(
                        name = "idx_notification_user_unread",
                        columnList = "user_id,is_read,created_at"
                )
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Notification extends BaseEntity {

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
            name = "user_id",
            nullable = false,
            updatable = false
    )
    private Long userId;

    @Column(
            name = "order_id",
            nullable = false,
            updatable = false
    )
    private Long orderId;

    @Enumerated(EnumType.STRING)
    @Column(
            nullable = false,
            length = 50
    )
    private NotificationType type;

    @Column(
            nullable = false,
            length = 200
    )
    private String title;

    @Column(
            nullable = false,
            length = 1000
    )
    private String message;

    @Column(
            name = "is_read",
            nullable = false
    )
    @Builder.Default
    private boolean read = false;
}
