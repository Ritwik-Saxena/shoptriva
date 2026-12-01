package com.shoptriva.payment.service;

import com.shoptriva.auth.entity.Role;
import com.shoptriva.auth.entity.User;
import com.shoptriva.auth.security.UserPrincipal;
import com.shoptriva.cart.entity.Cart;
import com.shoptriva.cart.entity.CartItem;
import com.shoptriva.catalog.entity.Category;
import com.shoptriva.catalog.entity.Product;
import com.shoptriva.checkout.entity.StockReservation;
import com.shoptriva.checkout.service.CheckoutService;
import com.shoptriva.checkout.service.StockReservationService;
import com.shoptriva.inventory.entity.Inventory;
import com.shoptriva.order.entity.OrderStatus;
import com.shoptriva.payment.dto.PaymentResponse;
import com.shoptriva.payment.entity.PaymentStatus;
import com.shoptriva.payment.gateway.PaymentGateway;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import java.math.BigDecimal;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {
        "shoptriva.reservation-expiry.enabled=false",
        "shoptriva.payment.razorpay.key-id=rzp_test_dummy"
})
@ActiveProfiles("test")
@Testcontainers
@DirtiesContext(
        classMode = DirtiesContext.ClassMode.AFTER_CLASS
)
class PaymentConcurrencyIntegrationTest {

    // ==========================================
    // MYSQL TESTCONTAINER CONFIGURATION
    // ==========================================

    @Container
    private static final MySQLContainer MYSQL =
            new MySQLContainer("mysql:8.0.36")
                    .withDatabaseName("shoptriva_payment_test")
                    .withUsername("payment_test")
                    .withPassword("payment_test")
                    .withCommand(
                            "--default-storage-engine=InnoDB",
                            "--transaction-isolation=REPEATABLE-READ",
                            "--innodb-lock-wait-timeout=20"
                    )
                    .withUrlParam("connectTimeout", "10000")
                    .withUrlParam("socketTimeout", "30000")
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
                "spring.jpa.hibernate.ddl-auto",
                () -> "create-only"
        );

        registry.add(
                "spring.datasource.hikari.maximum-pool-size",
                () -> 4
        );

        registry.add(
                "spring.datasource.hikari.connection-timeout",
                () -> 10000
        );
    }

    // ==========================================
    // DEPENDENCIES
    // ==========================================

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private CheckoutService checkoutService;

    @Autowired
    private StockReservationService reservationService;

    @Autowired
    private PaymentTransactionService paymentService;

    @Autowired
    private WebhookTransactionService webhookService;

    // Initial available stock = 10
    // Checkout quantity = 2
    // Price per item = INR 100
    // Total payment = INR 200

    private static final long AMOUNT_MINOR = 20000L;

    @BeforeEach
    void verifyDisposableDatabase() {

        assertThat(
                jdbc.queryForObject(
                        "select database()",
                        String.class
                )
        ).isEqualTo(MYSQL.getDatabaseName());

        assertThat(
                jdbc.queryForList(
                        """
                        select engine
                        from information_schema.tables
                        where table_schema = database()
                          and table_type = 'BASE TABLE'
                        """,
                        String.class
                )
        ).isNotEmpty().allMatch("InnoDB"::equals);
    }

    // ==========================================
    // 1. CONCURRENT PAYMENT INITIATION
    // ==========================================

    @Test
    void concurrentInitiationShouldCreateOnlyOnePayment()
            throws Exception {

        Fixture fixture = createCheckout();

        String key = UUID.randomUUID().toString();

        RaceResult<PaymentTransactionService.InitiationResult,
                PaymentTransactionService.InitiationResult> result =
                contend(
                        () -> paymentService.preparePayment(
                                fixture.orderId(),
                                fixture.userId(),
                                key
                        ),
                        () -> paymentService.preparePayment(
                                fixture.orderId(),
                                fixture.userId(),
                                key
                        )
                );

        assertThat(result.first().newSession())
                .isTrue();

        assertThat(result.second().newSession())
                .isFalse();

        assertThat(result.first().payment().paymentId())
                .isEqualTo(
                        result.second().payment().paymentId()
                );

        assertThat(
                jdbc.queryForObject(
                        """
                        select count(*)
                        from payments
                        where order_id = ?
                        """,
                        Long.class,
                        fixture.orderId()
                )
        ).isEqualTo(1L);

        assertInventory(fixture, 8);

        assertOrderStatus(fixture, "PENDING");
    }

    // ==========================================
    // 2. CONCURRENT DUPLICATE PAYMENT CAPTURE
    // ==========================================

    @Test
    void concurrentCaptureShouldConfirmOrderOnlyOnce()
            throws Exception {

        Fixture fixture = createCheckout();

        PaymentResponse payment =
                createPaymentSession(fixture);

        var gatewayPayment = capturedPayment(payment);

        var result = contend(
                () -> paymentService.applyGatewayPayment(
                        fixture.orderId(),
                        payment.paymentId(),
                        gatewayPayment
                ),
                () -> paymentService.applyGatewayPayment(
                        fixture.orderId(),
                        payment.paymentId(),
                        gatewayPayment
                )
        );

        assertThat(result.first().paymentStatus())
                .isEqualTo(PaymentStatus.COMPLETED);

        assertThat(result.second().paymentStatus())
                .isEqualTo(PaymentStatus.COMPLETED);

        assertSuccessfulPayment(fixture, payment);

        assertAttemptCount(payment, 1L);
    }

    // ==========================================
    // 3. CONCURRENT WEBHOOK AND VERIFICATION
    // ==========================================

    @Test
    void concurrentWebhookAndVerificationShouldBeIdempotent()
            throws Exception {

        Fixture fixture = createCheckout();

        PaymentResponse payment =
                createPaymentSession(fixture);

        var gatewayPayment = capturedPayment(payment);

        String eventId =
                "evt_" + UUID.randomUUID();

        webhookService.registerEvent(
                eventId,
                "payment.captured",
                """
                {"event":"payment.captured"}
                """
        );

        // Verification transaction acquires the order lock first.
        // The webhook transaction then waits for that same lock.

        contend(
                () -> paymentService.applyGatewayPayment(
                        fixture.orderId(),
                        payment.paymentId(),
                        gatewayPayment
                ),
                () -> {
                    webhookService.processEvent(
                            eventId,
                            gatewayPayment
                    );

                    return true;
                }
        );

        assertSuccessfulPayment(fixture, payment);

        assertAttemptCount(payment, 1L);

        // Webhook must also finish successfully
        assertThat(
                jdbc.queryForObject(
                        """
                        select processing_status
                        from payment_webhook_events
                        where provider_event_id = ?
                        """,
                        String.class,
                        eventId
                )
        ).isEqualTo("PROCESSED");

        assertThat(
                jdbc.queryForObject(
                        """
                        select attempt_count
                        from payment_webhook_events
                        where provider_event_id = ?
                        """,
                        Integer.class,
                        eventId
                )
        ).isEqualTo(1);
    }

    // ==========================================
    // 4. EXPIRY WINS AGAINST PAYMENT
    // ==========================================

    @Test
    void expiryWinningShouldRequireRefund()
            throws Exception {

        Fixture fixture = createCheckout();

        PaymentResponse payment =
                createPaymentSession(fixture);

        var gatewayPayment = capturedPayment(payment);

        // Make the reservation eligible for expiry
        makeReservationDue(fixture);

        var result = contend(
                () -> reservationService.expireForOrder(
                        fixture.orderId()
                ),
                () -> paymentService.applyGatewayPayment(
                        fixture.orderId(),
                        payment.paymentId(),
                        gatewayPayment
                )
        );

        assertThat(result.first()).isTrue();

        assertThat(result.second().paymentStatus())
                .isEqualTo(PaymentStatus.REFUND_REQUIRED);

        assertThat(result.second().orderStatus())
                .isEqualTo(OrderStatus.CANCELLED);

        assertOrderStatus(fixture, "CANCELLED");

        assertReservationStatus(fixture, "EXPIRED");

        assertPaymentStatus(payment, "REFUND_REQUIRED");

        // Reserved stock must have been restored
        assertInventory(fixture, 10);

        assertAttemptCount(payment, 1L);

        assertAttemptStatus(payment, "REFUND_PENDING");
    }

    // ==========================================
    // 5. PAYMENT WINS AGAINST EXPIRY
    // ==========================================

    @Test
    void paymentWinningShouldPreventInventoryRestoration()
            throws Exception {

        Fixture fixture = createCheckout();

        PaymentResponse payment =
                createPaymentSession(fixture);

        var gatewayPayment = capturedPayment(payment);

        // Payment obtains the order lock first.
        // The expiry operation must wait until payment commits.

        var result = contend(
                () -> paymentService.applyGatewayPayment(
                        fixture.orderId(),
                        payment.paymentId(),
                        gatewayPayment
                ),
                () -> reservationService.expireForOrder(
                        fixture.orderId()
                )
        );

        assertThat(result.first().paymentStatus())
                .isEqualTo(PaymentStatus.COMPLETED);

        assertThat(result.second())
                .isFalse();

        assertSuccessfulPayment(fixture, payment);

        // Even after the expiry timestamp passes,
        // committed reservations cannot restore inventory.
        makeReservationDue(fixture);

        assertThat(
                reservationService.expireForOrder(
                        fixture.orderId()
                )
        ).isFalse();

        assertSuccessfulPayment(fixture, payment);

        assertAttemptCount(payment, 1L);
    }

    // ==========================================
    // 6. ATOMIC TRANSACTION ROLLBACK
    // ==========================================

    @Test
    void paymentFailureShouldRollbackAllLocalChanges() {

        Fixture fixture = createCheckout();

        PaymentResponse payment =
                createPaymentSession(fixture);

        var gatewayPayment = capturedPayment(payment);

        TransactionTemplate transaction =
                new TransactionTemplate(transactionManager);

        transaction.setIsolationLevel(
                TransactionDefinition.ISOLATION_READ_COMMITTED
        );

        assertThatThrownBy(() ->
                transaction.executeWithoutResult(status -> {

                    paymentService.applyGatewayPayment(
                            fixture.orderId(),
                            payment.paymentId(),
                            gatewayPayment
                    );

                    // Force actual SQL writes before failure
                    entityManager.flush();

                    assertSuccessfulPayment(
                            fixture,
                            payment
                    );

                    assertAttemptCount(payment, 1L);

                    throw new IllegalStateException(
                            "Injected payment processing failure"
                    );
                })
        ).isInstanceOf(IllegalStateException.class)
                .hasMessage(
                        "Injected payment processing failure"
                );

        // Verify that all SQL changes were rolled back

        assertOrderStatus(fixture, "PENDING");

        assertReservationStatus(fixture, "RESERVED");

        assertPaymentStatus(payment, "CREATED");

        assertInventory(fixture, 8);

        assertAttemptCount(payment, 0L);

        // Retry after rollback should succeed
        PaymentResponse response =
                paymentService.applyGatewayPayment(
                        fixture.orderId(),
                        payment.paymentId(),
                        gatewayPayment
                );

        assertThat(response.paymentStatus())
                .isEqualTo(PaymentStatus.COMPLETED);

        assertSuccessfulPayment(fixture, payment);

        assertAttemptCount(payment, 1L);
    }

    // ==========================================
    // CONCURRENT TRANSACTION HELPER
    // ==========================================

    private <A, B> RaceResult<A, B> contend(
            Supplier<A> firstAction,
            Supplier<B> secondAction
    ) throws Exception {

        ExecutorService workers =
                Executors.newFixedThreadPool(2);

        CompletableFuture<Void> firstReady =
                new CompletableFuture<>();

        CountDownLatch allowCommit =
                new CountDownLatch(1);

        Future<A> first = null;

        Future<B> second = null;

        try {

            // First worker executes inside a real transaction
            first = workers.submit(() -> {

                TransactionTemplate transaction =
                        new TransactionTemplate(
                                transactionManager
                        );

                transaction.setIsolationLevel(
                        TransactionDefinition
                                .ISOLATION_READ_COMMITTED
                );

                return transaction.execute(status -> {

                    try {

                        A result = firstAction.get();

                        entityManager.flush();

                        // Signal that first transaction
                        // has completed its work but not committed
                        firstReady.complete(null);

                        if (!allowCommit.await(
                                20,
                                TimeUnit.SECONDS
                        )) {

                            throw new IllegalStateException(
                                    "Commit gate timed out"
                            );
                        }

                        return result;

                    } catch (InterruptedException exception) {

                        Thread.currentThread().interrupt();

                        firstReady.completeExceptionally(
                                exception
                        );

                        throw new IllegalStateException(
                                exception
                        );

                    } catch (RuntimeException | Error exception) {

                        firstReady.completeExceptionally(
                                exception
                        );

                        throw exception;
                    }
                });
            });

            firstReady.get(
                    15,
                    TimeUnit.SECONDS
            );

            // Second worker starts a separate transaction
            second = workers.submit(secondAction::get);

            // Confirm actual database lock contention
            assertOrderLockWait();

            assertThat(second.isDone()).isFalse();

            // Release first transaction
            allowCommit.countDown();

            A firstResult =
                    first.get(30, TimeUnit.SECONDS);

            B secondResult =
                    second.get(30, TimeUnit.SECONDS);

            return new RaceResult<>(
                    firstResult,
                    secondResult
            );

        } finally {

            allowCommit.countDown();

            if (first != null && !first.isDone()) {
                first.cancel(true);
            }

            if (second != null && !second.isDone()) {
                second.cancel(true);
            }

            workers.shutdownNow();

            assertThat(
                    workers.awaitTermination(
                            30,
                            TimeUnit.SECONDS
                    )
            ).isTrue();
        }
    }

    // ==========================================
    // VERIFY ACTUAL MYSQL ORDER LOCK CONTENTION
    // ==========================================

    private void assertOrderLockWait() throws Exception {

        // Observer connection is restricted to the
        // disposable MySQL Testcontainer.

        try (
                var connection = DriverManager.getConnection(
                        MYSQL.getJdbcUrl(),
                        "root",
                        MYSQL.getPassword()
                );

                var statement = connection.prepareStatement(
                        """
                        select w.requesting_thread_id,
                               w.blocking_thread_id
                        from performance_schema.data_lock_waits w
                        join performance_schema.data_locks l
                          on l.engine_lock_id =
                             w.requesting_engine_lock_id
                         and l.engine = w.engine
                        where l.object_schema = ?
                          and l.object_name = 'orders'
                        """
                )
        ) {

            statement.setString(
                    1,
                    MYSQL.getDatabaseName()
            );

            statement.setQueryTimeout(5);

            long deadline =
                    System.nanoTime()
                            + TimeUnit.SECONDS.toNanos(10);

            do {

                try (var rows = statement.executeQuery()) {

                    if (rows.next()) {

                        assertThat(rows.getLong(1))
                                .isNotEqualTo(rows.getLong(2));

                        return;
                    }
                }

                Thread.sleep(25);

            } while (System.nanoTime() < deadline);

            fail(
                    "Expected concurrent transactions "
                            + "waiting on the MySQL order lock"
            );
        }
    }

    // ==========================================
    // CREATE REAL CHECKOUT FIXTURE
    // ==========================================

    private Fixture createCheckout() {

        TransactionTemplate transaction =
                new TransactionTemplate(transactionManager);

        Seed seed = transaction.execute(status -> {

            String uniqueName =
                    UUID.randomUUID().toString();

            User user = User.builder()
                    .name(uniqueName)
                    .email(uniqueName + "@example.com")
                    .password("unused-test-password")
                    .role(Role.CUSTOMER)
                    .enabled(true)
                    .build();

            entityManager.persist(user);

            Cart cart = Cart.builder()
                    .user(user)
                    .build();

            entityManager.persist(cart);

            Category category = Category.builder()
                    .name(uniqueName)
                    .build();

            entityManager.persist(category);

            Product product = Product.builder()
                    .name("Payment Test Product")
                    .category(category)
                    .price(new BigDecimal("100.00"))
                    .build();

            entityManager.persist(product);

            Inventory inventory = Inventory.builder()
                    .product(product)
                    .availableQuantity(10)
                    .build();

            entityManager.persist(inventory);

            CartItem cartItem = CartItem.builder()
                    .cart(cart)
                    .product(product)
                    .quantity(2)
                    .build();

            entityManager.persist(cartItem);

            entityManager.flush();

            return new Seed(
                    UserPrincipal.from(user),
                    product.getId()
            );
        });

        assertThat(seed).isNotNull();

        var context =
                SecurityContextHolder.createEmptyContext();

        context.setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        seed.principal(),
                        null,
                        seed.principal().getAuthorities()
                )
        );

        SecurityContextHolder.setContext(context);

        try {

            var order = checkoutService.checkout(
                    UUID.randomUUID().toString()
            );

            Fixture fixture = new Fixture(
                    order.getOrderId(),
                    seed.principal().getId(),
                    seed.productId()
            );

            assertOrderStatus(fixture, "PENDING");

            assertReservationStatus(fixture, "RESERVED");

            assertInventory(fixture, 8);

            return fixture;

        } finally {

            SecurityContextHolder.clearContext();
        }
    }

    // ==========================================
    // CREATE LOCAL PAYMENT SESSION
    // ==========================================

    private PaymentResponse createPaymentSession(
            Fixture fixture
    ) {

        var result = paymentService.preparePayment(
                fixture.orderId(),
                fixture.userId(),
                UUID.randomUUID().toString()
        );

        assertThat(result.newSession()).isTrue();

        PaymentResponse payment = result.payment();

        assertThat(payment.amountMinor())
                .isEqualTo(AMOUNT_MINOR);

        // Simulate the trusted response from Razorpay.
        // No external HTTP requests are performed.

        var gatewayOrder =
                new PaymentGateway.GatewayOrder(
                        "order_test_" + UUID.randomUUID(),
                        AMOUNT_MINOR,
                        "INR",
                        "shoptriva_" + payment.paymentId(),
                        "created"
                );

        PaymentResponse response =
                paymentService.completeInitiation(
                        fixture.orderId(),
                        payment.paymentId(),
                        gatewayOrder
                );

        assertThat(response.paymentStatus())
                .isEqualTo(PaymentStatus.CREATED);

        return response;
    }

    // ==========================================
    // SIMULATE CAPTURED GATEWAY PAYMENT
    // ==========================================

    private PaymentGateway.GatewayPayment capturedPayment(
            PaymentResponse payment
    ) {

        return new PaymentGateway.GatewayPayment(
                "pay_test_" + UUID.randomUUID(),
                payment.providerOrderId(),
                AMOUNT_MINOR,
                "INR",
                "captured",
                true,
                "netbanking"
        );
    }

    // ==========================================
    // MAKE RESERVATIONS DUE
    // ==========================================

    private void makeReservationDue(Fixture fixture) {

        new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> {

                    var reservations =
                            entityManager.createQuery(
                                            """
                                            select r
                                            from StockReservation r
                                            where r.order.id = :orderId
                                            """,
                                            StockReservation.class
                                    )
                                    .setParameter(
                                            "orderId",
                                            fixture.orderId()
                                    )
                                    .getResultList();

                    assertThat(reservations)
                            .isNotEmpty();

                    reservations.forEach(reservation ->
                            reservation.setExpiresAt(
                                    Instant.now().minusSeconds(60)
                            )
                    );

                    entityManager.flush();
                });
    }

    // ==========================================
    // DATABASE ASSERTIONS
    // ==========================================

    private void assertSuccessfulPayment(
            Fixture fixture,
            PaymentResponse payment
    ) {

        assertOrderStatus(fixture, "CONFIRMED");

        assertReservationStatus(fixture, "COMMITTED");

        assertPaymentStatus(payment, "COMPLETED");

        assertAttemptStatus(payment, "CAPTURED");

        // Inventory was already deducted during checkout
        assertInventory(fixture, 8);
    }

    private void assertOrderStatus(
            Fixture fixture,
            String expected
    ) {

        assertThat(
                jdbc.queryForObject(
                        """
                        select status
                        from orders
                        where id = ?
                        """,
                        String.class,
                        fixture.orderId()
                )
        ).isEqualTo(expected);
    }

    private void assertReservationStatus(
            Fixture fixture,
            String expected
    ) {

        assertThat(
                jdbc.queryForList(
                        """
                        select status
                        from stock_reservations
                        where order_id = ?
                        """,
                        String.class,
                        fixture.orderId()
                )
        ).containsExactly(expected);
    }

    private void assertPaymentStatus(
            PaymentResponse payment,
            String expected
    ) {

        assertThat(
                jdbc.queryForObject(
                        """
                        select status
                        from payments
                        where id = ?
                        """,
                        String.class,
                        payment.paymentId()
                )
        ).isEqualTo(expected);
    }

    private void assertAttemptStatus(
            PaymentResponse payment,
            String expected
    ) {

        assertThat(
                jdbc.queryForList(
                        """
                        select status
                        from payment_attempts
                        where payment_id = ?
                        """,
                        String.class,
                        payment.paymentId()
                )
        ).containsExactly(expected);
    }

    private void assertAttemptCount(
            PaymentResponse payment,
            long expected
    ) {

        assertThat(
                jdbc.queryForObject(
                        """
                        select count(*)
                        from payment_attempts
                        where payment_id = ?
                        """,
                        Long.class,
                        payment.paymentId()
                )
        ).isEqualTo(expected);
    }

    private void assertInventory(
            Fixture fixture,
            int expected
    ) {

        assertThat(
                jdbc.queryForObject(
                        """
                        select available_quantity
                        from inventories
                        where product_id = ?
                        """,
                        Integer.class,
                        fixture.productId()
                )
        ).isEqualTo(expected);
    }

    // ==========================================
    // TEST RECORDS
    // ==========================================

    private record Seed(
            UserPrincipal principal,
            Long productId
    ) {}

    private record Fixture(
            Long orderId,
            Long userId,
            Long productId
    ) {}

    private record RaceResult<A, B>(
            A first,
            B second
    ) {}
}
