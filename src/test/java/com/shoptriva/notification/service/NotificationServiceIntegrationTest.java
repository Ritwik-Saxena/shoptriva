package com.shoptriva.notification.service;

import com.shoptriva.notification.entity.Notification;
import com.shoptriva.notification.enums.NotificationType;
import com.shoptriva.notification.repository.NotificationRepository;
import com.shoptriva.notification.repository.ProcessedEventRepository;

import com.shoptriva.order.event.OrderConfirmedEvent;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {

        "spring.flyway.enabled=true",

        "spring.flyway.baseline-on-migrate=false",

        "spring.jpa.hibernate.ddl-auto=validate",

        "shoptriva.cache.enabled=false",

        "shoptriva.kafka.enabled=false",

        "shoptriva.kafka.consumer.enabled=false",

        "shoptriva.outbox.publisher.enabled=false",

        "shoptriva.reservation-expiry.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
@DirtiesContext(
        classMode = DirtiesContext.ClassMode.AFTER_CLASS
)
class NotificationServiceIntegrationTest {

    @Container
    private static final MySQLContainer MYSQL =
            new MySQLContainer("mysql:8.0.36")

                    .withDatabaseName(
                            "shoptriva_notification_test"
                    )

                    .withUsername("notification_test")

                    .withPassword("notification_test")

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
    }

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private ProcessedEventRepository processedEventRepository;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void cleanDatabase() {

        notificationRepository.deleteAllInBatch();

        processedEventRepository.deleteAllInBatch();
    }

    // ==========================================
    // 1. SUCCESSFUL EVENT PROCESSING
    // ==========================================

    @Test
    void shouldCreateNotificationAndProcessedMarker() {

        OrderConfirmedEvent event =
                createEvent(1L, 1L);

        notificationService
                .processOrderConfirmed(event);

        Notification notification =
                notificationRepository
                        .findByEventId(event.eventId())
                        .orElseThrow();

        assertThat(notification.getOrderId())
                .isEqualTo(event.orderId());

        assertThat(notification.getUserId())
                .isEqualTo(event.userId());

        assertThat(notification.getType())
                .isEqualTo(
                        NotificationType.ORDER_CONFIRMED
                );

        assertThat(notification.getTitle())
                .isEqualTo("Order Confirmed");

        assertThat(notification.isRead())
                .isFalse();

        assertThat(
                processedEventRepository
                        .existsByEventIdAndConsumerName(
                                event.eventId(),
                                NotificationService.CONSUMER_NAME
                        )
        ).isTrue();
    }

    // ==========================================
    // 2. DUPLICATE EVENT PROCESSING
    // ==========================================

    @Test
    void shouldIgnoreDuplicateEvents() {

        OrderConfirmedEvent event =
                createEvent(2L, 1L);

        for (int attempt = 0; attempt < 10; attempt++) {

            notificationService
                    .processOrderConfirmed(event);
        }

        assertThat(
                notificationRepository.count()
        ).isEqualTo(1);

        assertThat(
                processedEventRepository
                        .countByEventIdAndConsumerName(
                                event.eventId(),
                                NotificationService.CONSUMER_NAME
                        )
        ).isEqualTo(1);
    }

    // ==========================================
    // 3. INDEPENDENT CUSTOMER NOTIFICATIONS
    // ==========================================

    @Test
    void shouldCreateNotificationsForDifferentCustomers() {

        OrderConfirmedEvent first =
                createEvent(3L, 1L);

        OrderConfirmedEvent second =
                createEvent(4L, 2L);

        notificationService
                .processOrderConfirmed(first);

        notificationService
                .processOrderConfirmed(second);

        assertThat(
                notificationRepository.count()
        ).isEqualTo(2);

        assertThat(
                notificationRepository
                        .countByUserIdAndReadFalse(1L)
        ).isEqualTo(1);

        assertThat(
                notificationRepository
                        .countByUserIdAndReadFalse(2L)
        ).isEqualTo(1);
    }

    // ==========================================
    // 4. ATOMIC ROLLBACK
    // ==========================================

    @Test
    void shouldRollbackProcessedMarkerWhenNotificationFails() {

        OrderConfirmedEvent event =
                createEvent(5L, 1L);

        // Insert a conflicting notification so that
        // the next insert violates the event ID
        // unique constraint.

        Notification existing =
                Notification.builder()

                        .eventId(event.eventId())

                        .orderId(event.orderId())

                        .userId(event.userId())

                        .type(
                                NotificationType.ORDER_CONFIRMED
                        )

                        .title("Existing notification")

                        .message("Conflict test")

                        .read(false)

                        .build();

        notificationRepository
                .saveAndFlush(existing);

        // Marker insertion succeeds initially,
        // but notification insertion must fail.

        assertThatThrownBy(() ->
                notificationService
                        .processOrderConfirmed(event)
        ).isInstanceOf(
                DataIntegrityViolationException.class
        );

        // The marker must not survive rollback.

        assertThat(
                processedEventRepository
                        .existsByEventIdAndConsumerName(
                                event.eventId(),
                                NotificationService.CONSUMER_NAME
                        )
        ).isFalse();

        assertThat(
                notificationRepository.count()
        ).isEqualTo(1);
    }

    // ==========================================
    // 5. SUCCESSFUL RETRY AFTER ROLLBACK
    // ==========================================

    @Test
    void shouldProcessEventSuccessfullyAfterFailureIsRemoved() {

        OrderConfirmedEvent event =
                createEvent(6L, 1L);

        Notification conflicting =
                Notification.builder()

                        .eventId(event.eventId())

                        .orderId(event.orderId())

                        .userId(event.userId())

                        .type(
                                NotificationType.ORDER_CONFIRMED
                        )

                        .title("Conflict")

                        .message("Temporary failure")

                        .read(false)

                        .build();

        notificationRepository
                .saveAndFlush(conflicting);

        assertThatThrownBy(() ->
                notificationService
                        .processOrderConfirmed(event)
        ).isInstanceOf(
                DataIntegrityViolationException.class
        );

        // Remove only the deliberately inserted
        // conflicting test record.

        jdbc.update(
                """
                DELETE FROM notifications
                WHERE event_id = ?
                """,
                event.eventId()
        );

        notificationService
                .processOrderConfirmed(event);

        assertThat(
                notificationRepository.count()
        ).isEqualTo(1);

        assertThat(
                processedEventRepository
                        .countByEventIdAndConsumerName(
                                event.eventId(),
                                NotificationService.CONSUMER_NAME
                        )
        ).isEqualTo(1);
    }

    // ==========================================
    // 6. DATABASE-LEVEL CUSTOMER ISOLATION
    // ==========================================

    @Test
    void shouldNotUpdateAnotherCustomersNotification() {

        OrderConfirmedEvent event =
                createEvent(7L, 1L);

        notificationService
                .processOrderConfirmed(event);

        Notification notification =
                notificationRepository
                        .findByEventId(event.eventId())
                        .orElseThrow();

        // Attempt modification as another customer.
        // The query must not update the notification.

        int updated = jdbc.update(
                """
                UPDATE notifications
                SET is_read = TRUE
                WHERE id = ?
                  AND user_id = ?
                  AND is_read = FALSE
                """,
                notification.getId(),
                99L
        );

        assertThat(updated)
                .isZero();

        Notification stored =
                notificationRepository
                        .findById(notification.getId())
                        .orElseThrow();

        assertThat(stored.isRead())
                .isFalse();
    }

    // ==========================================
    // HELPER METHOD
    // ==========================================

    private OrderConfirmedEvent createEvent(
            Long orderId,
            Long userId
    ) {

        return new OrderConfirmedEvent(

                UUID.randomUUID().toString(),

                "ORDER_CONFIRMED",

                1,

                orderId,

                userId,

                orderId,

                999900L,

                "INR",

                Instant.now().toString()
        );
    }
}
