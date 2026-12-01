package com.shoptriva.common.cache;

import com.shoptriva.catalog.dto.CategoryRequest;
import com.shoptriva.catalog.dto.CategoryResponse;
import com.shoptriva.catalog.dto.ProductRequest;
import com.shoptriva.catalog.dto.ProductResponse;
import com.shoptriva.catalog.dto.ProductSummaryResponse;
import com.shoptriva.catalog.service.CategoryService;
import com.shoptriva.catalog.service.ProductService;

import jakarta.persistence.EntityManagerFactory;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.DockerClientFactory;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "shoptriva.cache.enabled=true",
        "spring.cache.type=redis",
        "spring.flyway.enabled=true",
        "spring.flyway.baseline-on-migrate=false",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "spring.data.redis.timeout=1s",
        "spring.data.redis.connect-timeout=1s",
        "shoptriva.reservation-expiry.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
@DirtiesContext(
        classMode = DirtiesContext.ClassMode.AFTER_CLASS
)
class RedisCacheIntegrationTest {

    // ==========================================
    // TEST CONTAINERS
    // ==========================================

    @Container
    static final MySQLContainer MYSQL =
            new MySQLContainer("mysql:8.0.36")
                    .withDatabaseName("shoptriva_cache_test")
                    .withUsername("cache_test")
                    .withPassword("cache_test")
                    .withStartupTimeout(
                            Duration.ofMinutes(2)
                    );

    @Container
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(
                    DockerImageName.parse(
                            "redis:7.4-alpine"
                    )
            )
                    .withExposedPorts(6379);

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
                "spring.datasource.hikari.maximum-pool-size",
                () -> 4
        );

        registry.add(
                "spring.data.redis.host",
                REDIS::getHost
        );

        registry.add(
                "spring.data.redis.port",
                () -> REDIS.getMappedPort(6379)
        );

        registry.add(
                "spring.data.redis.password",
                () -> ""
        );
    }

    // ==========================================
    // DEPENDENCIES
    // ==========================================

    @Autowired
    private ProductService productService;

    @Autowired
    private CategoryService categoryService;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private CategoryResponse category;
    private ProductResponse product;

    private static final String PREFIX =
            "shoptriva:v1:";

    private static final String CATEGORY_LIST_KEY =
            PREFIX + "category-list::all";

    private static final String PRODUCT_SUMMARIES_KEY =
            PREFIX + "product-summaries::all";

    // ==========================================
    // TEST SETUP
    // ==========================================

    @BeforeEach
    void setUp() throws Exception {

        // Flush only the isolated Redis test container.
        var result = REDIS.execInContainer(
                "redis-cli",
                "FLUSHDB"
        );

        assertThat(result.getExitCode()).isZero();

        category = createCategory();
        product = createProduct(category.getId());

        statistics().clear();
    }

    // ==========================================
    // 1. PRODUCT CACHE MISS
    // ==========================================

    @Test
    void shouldPopulateProductCacheOnMiss() {

        String key = productKey(product.getId());

        assertThat(redisTemplate.hasKey(key))
                .isFalse();

        ProductResponse response =
                productService.getProductById(
                        product.getId()
                );

        assertThat(response)
                .isEqualTo(product);

        assertThat(redisTemplate.hasKey(key))
                .isTrue();

        String cachedJson = redisTemplate
                .opsForValue()
                .get(key);

        assertThat(cachedJson)
                .contains(product.getName())
                .contains("\"categoryId\"")
                .contains("\"price\"");
    }

    // ==========================================
    // 2. PRODUCT CACHE HIT
    // ==========================================

    @Test
    void shouldServeProductWithoutDatabaseQueryOnHit() {

        ProductResponse first =
                productService.getProductById(
                        product.getId()
                );

        statistics().clear();

        ProductResponse second =
                productService.getProductById(
                        product.getId()
                );

        assertThat(second).isEqualTo(first);

        assertThat(
                statistics()
                        .getPrepareStatementCount()
        ).isZero();
    }

    // ==========================================
    // 3. CATEGORY CACHE
    // ==========================================

    @Test
    void shouldCacheIndividualCategory() {

        CategoryResponse first =
                categoryService.getCategoryById(
                        category.getId()
                );

        statistics().clear();

        CategoryResponse second =
                categoryService.getCategoryById(
                        category.getId()
                );

        assertThat(second).isEqualTo(first);

        assertThat(
                redisTemplate.hasKey(
                        categoryKey(category.getId())
                )
        ).isTrue();

        assertThat(
                statistics()
                        .getPrepareStatementCount()
        ).isZero();
    }

    // ==========================================
    // 4. CATEGORY LIST SERIALIZATION
    // ==========================================

    @Test
    void shouldDeserializeCategoryListCorrectly() {

        List<CategoryResponse> first =
                categoryService.getAllCategories();

        statistics().clear();

        List<CategoryResponse> second =
                categoryService.getAllCategories();

        assertThat(second)
                .containsExactlyElementsOf(first);

        assertThat(second)
                .allSatisfy(item ->
                        assertThat(item)
                                .isInstanceOf(
                                        CategoryResponse.class
                                )
                );

        assertThat(
                redisTemplate.hasKey(CATEGORY_LIST_KEY)
        ).isTrue();

        assertThat(
                statistics()
                        .getPrepareStatementCount()
        ).isZero();
    }

    // ==========================================
    // 5. PRODUCT SUMMARY SERIALIZATION
    // ==========================================

    @Test
    void shouldDeserializeProductSummariesCorrectly() {

        List<ProductSummaryResponse> first =
                productService.getProductSummaries();

        statistics().clear();

        List<ProductSummaryResponse> second =
                productService.getProductSummaries();

        assertThat(second)
                .containsExactlyElementsOf(first);

        assertThat(second)
                .allSatisfy(item ->
                        assertThat(item)
                                .isInstanceOf(
                                        ProductSummaryResponse.class
                                )
                );

        assertThat(
                redisTemplate.hasKey(
                        PRODUCT_SUMMARIES_KEY
                )
        ).isTrue();

        assertThat(
                statistics()
                        .getPrepareStatementCount()
        ).isZero();
    }

    // ==========================================
    // 6. PRODUCT CREATION INVALIDATION
    // ==========================================

    @Test
    void shouldInvalidateSummariesAfterProductCreation() {

        List<ProductSummaryResponse> before =
                productService.getProductSummaries();

        assertThat(
                redisTemplate.hasKey(
                        PRODUCT_SUMMARIES_KEY
                )
        ).isTrue();

        ProductResponse created =
                createProduct(category.getId());

        assertThat(
                redisTemplate.hasKey(
                        PRODUCT_SUMMARIES_KEY
                )
        ).isFalse();

        List<ProductSummaryResponse> after =
                productService.getProductSummaries();

        assertThat(after)
                .hasSize(before.size() + 1);

        assertThat(after)
                .extracting(ProductSummaryResponse::getId)
                .contains(created.getId());
    }

    // ==========================================
    // 7. CATEGORY CREATION INVALIDATION
    // ==========================================

    @Test
    void shouldInvalidateCategoryListAfterCreation() {

        List<CategoryResponse> before =
                categoryService.getAllCategories();

        assertThat(
                redisTemplate.hasKey(CATEGORY_LIST_KEY)
        ).isTrue();

        CategoryResponse created = createCategory();

        assertThat(
                redisTemplate.hasKey(CATEGORY_LIST_KEY)
        ).isFalse();

        List<CategoryResponse> after =
                categoryService.getAllCategories();

        assertThat(after)
                .hasSize(before.size() + 1);

        assertThat(after)
                .extracting(CategoryResponse::getId)
                .contains(created.getId());
    }

    // ==========================================
    // 8. TRANSACTION ROLLBACK
    // ==========================================

    @Test
    void shouldPreserveCacheWhenTransactionRollsBack() {

        productService.getProductSummaries();

        String originalCache =
                redisTemplate.opsForValue()
                        .get(PRODUCT_SUMMARIES_KEY);

        Long originalCount =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM products",
                        Long.class
                );

        TransactionTemplate transaction =
                new TransactionTemplate(
                        transactionManager
                );

        transaction.executeWithoutResult(status -> {

            createProduct(category.getId());

            status.setRollbackOnly();
        });

        Long finalCount =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM products",
                        Long.class
                );

        assertThat(finalCount)
                .isEqualTo(originalCount);

        assertThat(
                redisTemplate.opsForValue()
                        .get(PRODUCT_SUMMARIES_KEY)
        ).isEqualTo(originalCache);
    }

    // ==========================================
    // 9. TTL CONFIGURATION
    // ==========================================

    @Test
    void shouldConfigureCorrectCacheTtls() {

        productService.getProductById(
                product.getId()
        );

        categoryService.getCategoryById(
                category.getId()
        );

        categoryService.getAllCategories();
        productService.getProductSummaries();

        assertTtl(
                productKey(product.getId()),
                600
        );

        assertTtl(
                categoryKey(category.getId()),
                1800
        );

        assertTtl(
                CATEGORY_LIST_KEY,
                1800
        );

        assertTtl(
                PRODUCT_SUMMARIES_KEY,
                300
        );
    }

    // ==========================================
    // 10. TTL EXPIRATION
    // ==========================================

    @Test
    void shouldReloadProductAfterCacheExpiration()
            throws InterruptedException {

        productService.getProductById(
                product.getId()
        );

        String key = productKey(product.getId());

        // Shorten TTL for testing instead of
        // waiting for the normal ten-minute TTL.
        assertThat(
                redisTemplate.expire(
                        key,
                        Duration.ofSeconds(1)
                )
        ).isTrue();

        // Wait for expiration with a bounded timeout.
        long deadline = System.nanoTime()
                + TimeUnit.SECONDS.toNanos(5);

        while (
                Boolean.TRUE.equals(
                        redisTemplate.hasKey(key)
                )
                        && System.nanoTime() < deadline
        ) {

            Thread.sleep(100);
        }

        assertThat(redisTemplate.hasKey(key))
                .isFalse();

        statistics().clear();

        ProductResponse response =
                productService.getProductById(
                        product.getId()
                );

        assertThat(response).isEqualTo(product);

        assertThat(
                statistics()
                        .getPrepareStatementCount()
        ).isGreaterThan(0L);

        assertThat(redisTemplate.hasKey(key))
                .isTrue();
    }

    // ==========================================
    // 11. REDIS READ FAILURE
    // ==========================================

    @Test
    void shouldFallbackToDatabaseWhenRedisUnavailable() {

        productService.getProductById(
                product.getId()
        );

        statistics().clear();

        pauseRedis();

        try {

            ProductResponse response =
                    productService.getProductById(
                            product.getId()
                    );

            assertThat(response)
                    .isEqualTo(product);

            assertThat(
                    statistics()
                            .getPrepareStatementCount()
            ).isGreaterThan(0L);

        } finally {

            resumeRedis();
        }
    }

    // ==========================================
    // 12. REDIS WRITE-SIDE FAILURE
    // ==========================================

    @Test
    void shouldCommitProductEvenWhenEvictionFails() {

        productService.getProductSummaries();

        Long originalCount =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM products",
                        Long.class
                );

        ProductResponse created;

        pauseRedis();

        try {

            // MySQL write must still succeed even
            // though Redis eviction times out.
            created = createProduct(
                    category.getId()
            );

        } finally {

            resumeRedis();
        }

        Long finalCount =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM products",
                        Long.class
                );

        assertThat(finalCount)
                .isEqualTo(originalCount + 1);

        Long persistedCount =
                jdbcTemplate.queryForObject(
                        """
                        SELECT COUNT(*)
                        FROM products
                        WHERE id = ?
                        """,
                        Long.class,
                        created.getId()
                );

        assertThat(persistedCount)
                .isEqualTo(1L);
    }

    // ==========================================
    // 13. REDIS RECOVERY
    // ==========================================

    @Test
    void shouldResumeCachingAfterRedisRecovers() {

        String key = productKey(product.getId());

        pauseRedis();

        try {

            ProductResponse response =
                    productService.getProductById(
                            product.getId()
                    );

            assertThat(response)
                    .isEqualTo(product);

        } finally {

            resumeRedis();
        }

        // Force a clean cache miss after recovery.
        redisTemplate.delete(key);

        ProductResponse first =
                productService.getProductById(
                        product.getId()
                );

        assertThat(redisTemplate.hasKey(key))
                .isTrue();

        statistics().clear();

        ProductResponse second =
                productService.getProductById(
                        product.getId()
                );

        assertThat(second).isEqualTo(first);

        assertThat(
                statistics()
                        .getPrepareStatementCount()
        ).isZero();
    }

    // ==========================================
    // HELPER METHODS
    // ==========================================

    private CategoryResponse createCategory() {

        CategoryRequest request =
                new CategoryRequest();

        request.setName(
                "Category-" + UUID.randomUUID()
        );

        request.setDescription(
                "Redis integration test category"
        );

        return categoryService.createCategory(request);
    }

    private ProductResponse createProduct(
            Long categoryId
    ) {

        ProductRequest request =
                new ProductRequest();

        request.setName(
                "Product-" + UUID.randomUUID()
        );

        request.setDescription(
                "Redis integration test product"
        );

        request.setPrice(
                new BigDecimal("999.00")
        );

        request.setCategoryId(categoryId);

        return productService.createProduct(request);
    }

    private Statistics statistics() {

        return entityManagerFactory
                .unwrap(SessionFactory.class)
                .getStatistics();
    }

    private String productKey(Long id) {

        return PREFIX + "products::" + id;
    }

    private String categoryKey(Long id) {

        return PREFIX + "categories::" + id;
    }

    private void assertTtl(
            String key,
            long maximumSeconds
    ) {

        Long ttl = redisTemplate.getExpire(
                key,
                TimeUnit.SECONDS
        );

        assertThat(ttl)
                .isNotNull()
                .isPositive()
                .isLessThanOrEqualTo(maximumSeconds);
    }

    private void pauseRedis() {

        DockerClientFactory.instance()
                .client()
                .pauseContainerCmd(
                        REDIS.getContainerId()
                )
                .exec();
    }

    private void resumeRedis() {

        DockerClientFactory.instance()
                .client()
                .unpauseContainerCmd(
                        REDIS.getContainerId()
                )
                .exec();
    }
}
