package com.shoptriva.notification;

import com.shoptriva.common.outbox.entity.OutboxEvent;
import com.shoptriva.common.outbox.enums.OutboxStatus;
import com.shoptriva.common.outbox.publisher.OutboxPublisher;
import com.shoptriva.common.outbox.repository.OutboxEventRepository;

import com.shoptriva.notification.entity.Notification;
import com.shoptriva.notification.enums.NotificationType;
import com.shoptriva.notification.repository.NotificationRepository;
import com.shoptriva.notification.repository.ProcessedEventRepository;
import com.shoptriva.notification.service.NotificationService;

import com.shoptriva.order.event.OrderConfirmedEvent;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;

import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(properties = {

        "spring.flyway.enabled=true",

        "spring.flyway.baseline-on-migrate=false",

        "spring.jpa.hibernate.ddl-auto=validate",

        "shoptriva.cache.enabled=false",

        "shoptriva.kafka.enabled=true",

        "shoptriva.kafka.consumer.enabled=true",

        "shoptriva.kafka.consumer.concurrency=1",

        "shoptriva.outbox.publisher.enabled=true",

        "shoptriva.outbox.publisher.poll-interval-ms=3600000",

        "shoptriva.reservation-expiry.enabled=false",

        "spring.kafka.consumer.auto-offset-reset=earliest",

        "spring.kafka.consumer.enable-auto-commit=false",

        "spring.kafka.listener.ack-mode=record"
})
@ActiveProfiles("test")
@Testcontainers
@DirtiesContext(
        classMode = DirtiesContext.ClassMode.AFTER_CLASS
)
class NotificationKafkaIntegrationTest {

    private static final String TOPIC =
            "shoptriva.order.confirmed.v1";

    private static final String DLT =
            TOPIC + ".DLT";

    private static final String GROUP =
            "shoptriva-notification-v1";

    private static final Duration ASYNC_TIMEOUT =
            Duration.ofSeconds(30);

    private static final Duration POLL_INTERVAL =
            Duration.ofMillis(200);

    // ==========================================
    // MYSQL TESTCONTAINER
    // ==========================================

    @Container
    private static final MySQLContainer MYSQL =
            new MySQLContainer("mysql:8.0.36")

                    .withDatabaseName(
                            "shoptriva_kafka_test"
                    )

                    .withUsername("kafka_test")

                    .withPassword("kafka_test")

                    .withStartupTimeout(
                            Duration.ofMinutes(2)
                    );

    // ==========================================
    // KAFKA TESTCONTAINER
    // ==========================================

    @Container
    private static final KafkaContainer KAFKA =
            new KafkaContainer(
                    "apache/kafka:4.1.2"
            )
                    .withStartupTimeout(
                            Duration.ofMinutes(2)
                    );

    // ==========================================
    // DYNAMIC TEST PROPERTIES
    // ==========================================

    @DynamicPropertySource
    static void configureProperties(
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
                "spring.kafka.bootstrap-servers",
                KAFKA::getBootstrapServers
        );

        registry.add(
                "spring.kafka.consumer.group-id",
                () -> GROUP
        );

        registry.add(
                "shoptriva.kafka.topics.order-confirmed",
                () -> TOPIC
        );

        createTopics();
    }

    // ==========================================
    // CREATE KAFKA TEST TOPICS
    // ==========================================

    private static void createTopics() {

        try (
                AdminClient admin =
                        AdminClient.create(
                                Map.of(
                                        "bootstrap.servers",
                                        KAFKA.getBootstrapServers()
                                )
                        )
        ) {

            var existingTopics =
                    admin.listTopics()
                            .names()
                            .get(
                                    30,
                                    TimeUnit.SECONDS
                            );

            // Create the main order confirmation topic
            if (!existingTopics.contains(TOPIC)) {

                admin.createTopics(
                        List.of(
                                new NewTopic(
                                        TOPIC,
                                        3,
                                        (short) 1
                                )
                        )
                ).all().get(
                        30,
                        TimeUnit.SECONDS
                );
            }

            // Create the corresponding dead-letter topic
            if (!existingTopics.contains(DLT)) {

                admin.createTopics(
                        List.of(
                                new NewTopic(
                                        DLT,
                                        3,
                                        (short) 1
                                )
                        )
                ).all().get(
                        30,
                        TimeUnit.SECONDS
                );
            }

        } catch (Exception exception) {

            throw new IllegalStateException(
                    "Failed to create Kafka test topics",
                    exception
            );
        }
    }

    // ==========================================
    // SPRING DEPENDENCIES
    // ==========================================

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private ProcessedEventRepository processedEventRepository;

    @Autowired
    private OutboxEventRepository outboxRepository;

    @Autowired
    private OutboxPublisher outboxPublisher;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    // ==========================================
    // 1. VALID EVENT CONSUMPTION
    // ==========================================

    @Test
    void shouldConsumeValidOrderConfirmedEvent()
            throws Exception {

        OrderConfirmedEvent event =
                createEvent(101L, 1L);

        publishEvent(event);

        await()
                .atMost(ASYNC_TIMEOUT)
                .pollInterval(POLL_INTERVAL)
                .untilAsserted(() -> {

                    // Kafka consumption is asynchronous.
                    // Retry the assertion until the
                    // notification is persisted.

                    var notificationOptional =
                            notificationRepository
                                    .findByEventId(
                                            event.eventId()
                                    );

                    assertThat(notificationOptional)
                            .as("Notification should be persisted")
                            .isPresent();

                    Notification notification =
                            notificationOptional.orElseThrow();

                    // Verify order ID
                    assertThat(notification.getOrderId())
                            .isEqualTo(101L);

                    // Verify customer ID
                    assertThat(notification.getUserId())
                            .isEqualTo(1L);

                    // Verify notification type
                    assertThat(notification.getType())
                            .isEqualTo(
                                    NotificationType.ORDER_CONFIRMED
                            );

                    // Verify notification title
                    assertThat(notification.getTitle())
                            .isEqualTo("Order Confirmed");

                    // Notification should initially be unread
                    assertThat(notification.isRead())
                            .isFalse();

                    // Verify exactly one processing marker
                    assertThat(
                            processedEventRepository
                                    .countByEventIdAndConsumerName(
                                            event.eventId(),
                                            NotificationService.CONSUMER_NAME
                                    )
                    ).isEqualTo(1);
                });
    }

    // ==========================================
    // 2. DUPLICATE KAFKA DELIVERY
    // ==========================================

    @Test
    void shouldCreateOnlyOneNotificationForDuplicateMessages()
            throws Exception {

        OrderConfirmedEvent event =
                createEvent(102L, 2L);

        // Publish the same event five times
        for (int i = 0; i < 5; i++) {

            publishEvent(event);
        }

        // Publish a subsequent event using the same
        // Kafka key as a processing barrier.

        OrderConfirmedEvent barrier =
                createEvent(102L, 2L);

        publishEvent(barrier);

        await()
                .atMost(ASYNC_TIMEOUT)
                .pollInterval(POLL_INTERVAL)
                .untilAsserted(() -> {

                    assertThat(
                            notificationRepository
                                    .findByEventId(
                                            barrier.eventId()
                                    )
                    )
                            .as("Processing barrier should exist")
                            .isPresent();
                });

        // Both events have the same partition key.
        // Therefore, the preceding duplicate records
        // have been handled before the barrier.

        assertThat(
                processedEventRepository
                        .countByEventIdAndConsumerName(
                                event.eventId(),
                                NotificationService.CONSUMER_NAME
                        )
        ).isEqualTo(1);

        assertThat(
                notificationRepository
                        .findByEventId(event.eventId())
        ).isPresent();

        // One notification for the original event
        // and one for the barrier event.

        assertThat(
                notificationRepository
                        .countByUserIdAndReadFalse(2L)
        ).isEqualTo(2);
    }

    // ==========================================
    // 3. INVALID JSON ROUTED TO DLT
    // ==========================================

    @Test
    void shouldRouteMalformedJsonToDeadLetterTopic()
            throws Exception {

        String messageKey =
                "malformed-" + UUID.randomUUID();

        String invalidPayload =
                "{invalid-json";

        kafkaTemplate.send(

                TOPIC,

                messageKey,

                invalidPayload

        ).get(
                20,
                TimeUnit.SECONDS
        );

        // Verify that the original malformed payload
        // is preserved in the dead-letter topic.

        assertThat(
                findDeadLetterPayload(messageKey)
        ).isEqualTo(invalidPayload);
    }

    // ==========================================
    // 4. UNSUPPORTED EVENT SCHEMA
    // ==========================================

    @Test
    void shouldRouteUnsupportedSchemaVersionToDlt()
            throws Exception {

        OrderConfirmedEvent event =
                new OrderConfirmedEvent(

                        UUID.randomUUID().toString(),

                        "ORDER_CONFIRMED",

                        999,

                        104L,

                        4L,

                        104L,

                        999900L,

                        "INR",

                        Instant.now().toString()
                );

        String messageKey =
                String.valueOf(event.orderId());

        String payload =
                objectMapper.writeValueAsString(event);

        kafkaTemplate.send(

                TOPIC,

                messageKey,

                payload

        ).get(
                20,
                TimeUnit.SECONDS
        );

        // Unsupported schema must be routed to DLT
        assertThat(
                findDeadLetterPayload(messageKey)
        ).isEqualTo(payload);

        // Invalid event must not create a notification
        assertThat(
                notificationRepository
                        .findByEventId(event.eventId())
        ).isEmpty();

        // Invalid event must not create a processed marker
        assertThat(
                processedEventRepository
                        .existsByEventIdAndConsumerName(
                                event.eventId(),
                                NotificationService.CONSUMER_NAME
                        )
        ).isFalse();
    }

    // ==========================================
    // 5. INCORRECT KAFKA MESSAGE KEY
    // ==========================================

    @Test
    void shouldRejectIncorrectKafkaMessageKey()
            throws Exception {

        OrderConfirmedEvent event =
                createEvent(105L, 5L);

        String incorrectKey =
                "wrong-" + UUID.randomUUID();

        String payload =
                objectMapper.writeValueAsString(event);

        // Publish a valid event with an invalid key
        kafkaTemplate.send(

                TOPIC,

                incorrectKey,

                payload

        ).get(
                20,
                TimeUnit.SECONDS
        );

        // Incorrect message key must result in DLT routing
        assertThat(
                findDeadLetterPayload(incorrectKey)
        ).isEqualTo(payload);

        // Ensure no notification was created
        assertThat(
                notificationRepository
                        .findByEventId(event.eventId())
        ).isEmpty();

        // Ensure no processing marker was created
        assertThat(
                processedEventRepository
                        .existsByEventIdAndConsumerName(
                                event.eventId(),
                                NotificationService.CONSUMER_NAME
                        )
        ).isFalse();
    }

    // ==========================================
    // 6. MULTIPLE INDEPENDENT EVENTS
    // ==========================================

    @Test
    void shouldProcessMultipleIndependentEvents()
            throws Exception {

        OrderConfirmedEvent first =
                createEvent(106L, 6L);

        OrderConfirmedEvent second =
                createEvent(107L, 7L);

        OrderConfirmedEvent third =
                createEvent(108L, 8L);

        publishEvent(first);

        publishEvent(second);

        publishEvent(third);

        await()
                .atMost(ASYNC_TIMEOUT)
                .pollInterval(POLL_INTERVAL)
                .untilAsserted(() -> {

                    // Verify all three notifications exist

                    assertThat(
                            notificationRepository
                                    .findByEventId(
                                            first.eventId()
                                    )
                    ).isPresent();

                    assertThat(
                            notificationRepository
                                    .findByEventId(
                                            second.eventId()
                                    )
                    ).isPresent();

                    assertThat(
                            notificationRepository
                                    .findByEventId(
                                            third.eventId()
                                    )
                    ).isPresent();

                    // Verify all three processing markers

                    assertThat(
                            processedEventRepository
                                    .countByEventIdAndConsumerName(
                                            first.eventId(),
                                            NotificationService.CONSUMER_NAME
                                    )
                    ).isEqualTo(1);

                    assertThat(
                            processedEventRepository
                                    .countByEventIdAndConsumerName(
                                            second.eventId(),
                                            NotificationService.CONSUMER_NAME
                                    )
                    ).isEqualTo(1);

                    assertThat(
                            processedEventRepository
                                    .countByEventIdAndConsumerName(
                                            third.eventId(),
                                            NotificationService.CONSUMER_NAME
                                    )
                    ).isEqualTo(1);
                });
    }

    // ==========================================
    // 7. OUTBOX TO KAFKA TO NOTIFICATION
    // ==========================================

    @Test
    void shouldPublishOutboxEventAndCreateNotification()
            throws Exception {

        OrderConfirmedEvent event =
                createEvent(109L, 9L);

        OutboxEvent outbox =
                OutboxEvent.builder()

                        .eventId(event.eventId())

                        .aggregateType("ORDER")

                        .aggregateId(event.orderId())

                        .eventType("ORDER_CONFIRMED")

                        .topic(TOPIC)

                        .payload(
                                objectMapper
                                        .writeValueAsString(event)
                        )

                        .status(OutboxStatus.PENDING)

                        .attemptCount(0)

                        .nextAttemptAt(
                                LocalDateTime.now(
                                        ZoneOffset.UTC
                                ).minusSeconds(1)
                        )

                        .build();

        OutboxEvent saved =
                outboxRepository.saveAndFlush(outbox);

        // Invoke the actual outbox publisher.
        // Avoid waiting for the scheduled polling cycle.

        outboxPublisher.publishPendingEvents();

        await()
                .atMost(ASYNC_TIMEOUT)
                .pollInterval(POLL_INTERVAL)
                .untilAsserted(() -> {

                    // Retrieve the persisted outbox event

                    var storedOptional =
                            outboxRepository
                                    .findById(saved.getId());

                    assertThat(storedOptional)
                            .as("Outbox event should exist")
                            .isPresent();

                    OutboxEvent stored =
                            storedOptional.orElseThrow();

                    // Verify successful Kafka publication

                    assertThat(stored.getStatus())
                            .isEqualTo(
                                    OutboxStatus.PUBLISHED
                            );

                    assertThat(stored.getPublishedAt())
                            .isNotNull();

                    assertThat(stored.getAttemptCount())
                            .isEqualTo(1);

                    // Verify worker lease cleanup

                    assertThat(stored.getLockToken())
                            .isNull();

                    assertThat(stored.getLockedUntil())
                            .isNull();

                    assertThat(stored.getLastError())
                            .isNull();

                    // Verify Kafka consumer created
                    // the corresponding notification.

                    var notificationOptional =
                            notificationRepository
                                    .findByEventId(
                                            event.eventId()
                                    );

                    assertThat(notificationOptional)
                            .as(
                                    "Kafka consumer should "
                                            + "create notification"
                            )
                            .isPresent();

                    Notification notification =
                            notificationOptional.orElseThrow();

                    // Verify notification contents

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

                    // Verify exactly one processing marker

                    assertThat(
                            processedEventRepository
                                    .countByEventIdAndConsumerName(
                                            event.eventId(),
                                            NotificationService.CONSUMER_NAME
                                    )
                    ).isEqualTo(1);
                });
    }

    // ==========================================
    // 8. LISTENER REGISTRATION
    // ==========================================

    @Test
    void shouldStartNotificationKafkaListener() {

        var listener =
                listenerRegistry.getListenerContainer(
                        "order-confirmed-notification-listener"
                );

        assertThat(listener)
                .as("Notification listener should be registered")
                .isNotNull();

        await()
                .atMost(ASYNC_TIMEOUT)
                .pollInterval(POLL_INTERVAL)
                .untilAsserted(() -> {

                    // Verify listener is running
                    assertThat(listener.isRunning())
                            .isTrue();

                    // Verify all three partitions are assigned
                    assertThat(
                            listener.getAssignedPartitions()
                    ).hasSize(3);
                });
    }

    // ==========================================
    // HELPER: PUBLISH VALID EVENT
    // ==========================================

    private void publishEvent(
            OrderConfirmedEvent event
    ) throws Exception {

        kafkaTemplate.send(

                TOPIC,

                String.valueOf(event.orderId()),

                objectMapper.writeValueAsString(event)

        ).get(
                20,
                TimeUnit.SECONDS
        );
    }

    // ==========================================
    // HELPER: CREATE VALID TEST EVENT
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

    // ==========================================
    // HELPER: FIND SPECIFIC DEAD-LETTER RECORD
    // ==========================================

    private String findDeadLetterPayload(
            String expectedKey
    ) {

        Map<String, Object> properties =
                Map.of(

                        ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
                        KAFKA.getBootstrapServers(),

                        ConsumerConfig.GROUP_ID_CONFIG,
                        "dlt-test-" + UUID.randomUUID(),

                        ConsumerConfig.AUTO_OFFSET_RESET_CONFIG,
                        "earliest",

                        ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG,
                        false,

                        ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,
                        StringDeserializer.class,

                        ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                        StringDeserializer.class
                );

        try (
                KafkaConsumer<String, String> consumer =
                        new KafkaConsumer<>(properties)
        ) {

            consumer.subscribe(
                    List.of(DLT)
            );

            long deadline =
                    System.nanoTime()
                            + ASYNC_TIMEOUT.toNanos();

            while (System.nanoTime() < deadline) {

                var records =
                        consumer.poll(
                                Duration.ofMillis(500)
                        );

                for (var record : records) {

                    // Match only the expected test event.
                    // Ignore records from other tests.

                    if (expectedKey.equals(record.key())) {

                        return record.value();
                    }
                }
            }

            throw new AssertionError(
                    "Expected DLT message not found: "
                            + expectedKey
            );
        }
    }
}
