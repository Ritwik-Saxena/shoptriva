package com.shoptriva.common.migration;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.flyway.baseline-on-migrate=false",
        "spring.flyway.clean-disabled=true",
        "spring.flyway.validate-on-migrate=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "shoptriva.reservation-expiry.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
@DirtiesContext(
        classMode = DirtiesContext.ClassMode.AFTER_CLASS
)
class FlywayMigrationIntegrationTest {

    @Container
    private static final MySQLContainer MYSQL =
            new MySQLContainer("mysql:8.0.36")
                    .withDatabaseName("shoptriva_migration_test")
                    .withUsername("migration_test")
                    .withPassword("migration_test")
                    .withStartupTimeout(Duration.ofMinutes(2));

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {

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
                () -> 4
        );
    }

    @Autowired
    private JdbcTemplate jdbc;

    // ==========================================
    // 1. VERIFY INITIAL SCHEMA
    // ==========================================

    @Test
    void shouldCreateAllApplicationTables() {

        var tables = jdbc.queryForList(
                """
                select table_name
                from information_schema.tables
                where table_schema = database()
                  and table_type = 'BASE TABLE'
                """,
                String.class
        );

        assertThat(tables)
                .containsExactlyInAnyOrder(
                        "users",
                        "categories",
                        "products",
                        "inventories",
                        "carts",
                        "cart_items",
                        "wishlists",
                        "wishlist_items",
                        "orders",
                        "order_items",
                        "stock_reservations",
                        "payments",
                        "payment_attempts",
                        "payment_webhook_events",
                        "flyway_schema_history"
                );
    }

    // ==========================================
    // 2. VERIFY FLYWAY MIGRATION HISTORY
    // ==========================================

    @Test
    void shouldRecordSuccessfulInitialMigration() {

        Long successfulMigrations = jdbc.queryForObject(
                """
                select count(*)
                from flyway_schema_history
                where version = '1'
                  and success = 1
                  and type = 'SQL'
                """,
                Long.class
        );

        assertThat(successfulMigrations)
                .isEqualTo(1L);
    }

    // ==========================================
    // 3. VERIFY CRITICAL UNIQUE CONSTRAINTS
    // ==========================================

    @Test
    void shouldPreserveCriticalUniqueConstraints() {

        var indexes = jdbc.queryForList(
                """
                select distinct index_name
                from information_schema.statistics
                where table_schema = database()
                  and non_unique = 0
                """,
                String.class
        );

        assertThat(indexes).contains(
                "uk_user_email",
                "uk_cart_user",
                "uk_cart_item_cart_product",
                "uk_inventory_product",
                "uk_orders_user_checkout_key",
                "uk_reservation_order_inventory",
                "uk_payment_order_initiation_key",
                "uk_payment_provider_order",
                "uk_attempt_provider_payment",
                "uk_webhook_provider_event",
                "uk_wishlist_user",
                "uk_wishlist_item_wishlist_product"
        );
    }

    // ==========================================
    // 4. VERIFY PERFORMANCE INDEXES
    // ==========================================

    @Test
    void shouldPreservePerformanceIndexes() {

        var indexes = jdbc.queryForList(
                """
                select distinct index_name
                from information_schema.statistics
                where table_schema = database()
                """,
                String.class
        );

        assertThat(indexes).contains(
                "idx_reservation_expiry",
                "idx_payment_order_status",
                "idx_payment_status_updated",
                "idx_attempt_payment_status",
                "idx_webhook_status_retry",
                "idx_webhook_status_processing"
        );
    }

    // ==========================================
    // 5. VERIFY STORAGE ENGINE
    // ==========================================

    @Test
    void shouldUseTransactionalStorageEngine() {

        var engines = jdbc.queryForList(
                """
                select engine
                from information_schema.tables
                where table_schema = database()
                  and table_type = 'BASE TABLE'
                """,
                String.class
        );

        assertThat(engines)
                .isNotEmpty()
                .allMatch("InnoDB"::equals);
    }
}
