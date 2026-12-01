package com.shoptriva.common.cache;

import com.shoptriva.catalog.dto.CategoryResponse;
import com.shoptriva.catalog.dto.ProductResponse;
import com.shoptriva.catalog.dto.ProductSummaryResponse;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.cache.BatchStrategies;

import org.springframework.data.redis.connection.RedisConnectionFactory;

import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;

import tools.jackson.databind.JavaType;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;

@Configuration
@EnableCaching
@ConditionalOnProperty(
        name = "shoptriva.cache.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class RedisCacheConfig implements CachingConfigurer {

    @Bean
    public RedisCacheManager cacheManager(
            RedisConnectionFactory connectionFactory
    ) {

        JsonMapper objectMapper = JsonMapper.builder()
                .build();

        // Explicit types for cached collections
        JavaType categoryListType = objectMapper
                .getTypeFactory()
                .constructCollectionType(
                        List.class,
                        CategoryResponse.class
                );

        JavaType productSummaryListType = objectMapper
                .getTypeFactory()
                .constructCollectionType(
                        List.class,
                        ProductSummaryResponse.class
                );

        RedisCacheConfiguration defaults =
                RedisCacheConfiguration
                        .defaultCacheConfig()
                        .disableCachingNullValues()
                        .computePrefixWith(cacheName ->
                                "shoptriva:v1:" + cacheName + "::"
                        )
                        .entryTtl(Duration.ofMinutes(5));

        Map<String, RedisCacheConfiguration> configurations =
                Map.of(

                        CacheNames.PRODUCTS,
                        defaults
                                .entryTtl(Duration.ofMinutes(10))
                                .serializeValuesWith(
                                        RedisSerializationContext
                                                .SerializationPair
                                                .fromSerializer(
                                                        new JacksonJsonRedisSerializer<>(
                                                                objectMapper,
                                                                ProductResponse.class
                                                        )
                                                )
                                ),

                        CacheNames.CATEGORIES,
                        defaults
                                .entryTtl(Duration.ofMinutes(30))
                                .serializeValuesWith(
                                        RedisSerializationContext
                                                .SerializationPair
                                                .fromSerializer(
                                                        new JacksonJsonRedisSerializer<>(
                                                                objectMapper,
                                                                CategoryResponse.class
                                                        )
                                                )
                                ),

                        CacheNames.CATEGORY_LIST,
                        defaults
                                .entryTtl(Duration.ofMinutes(30))
                                .serializeValuesWith(
                                        RedisSerializationContext
                                                .SerializationPair
                                                .fromSerializer(
                                                        new JacksonJsonRedisSerializer<>(
                                                                objectMapper,
                                                                categoryListType
                                                        )
                                                )
                                ),

                        CacheNames.PRODUCT_SUMMARIES,
                        defaults
                                .entryTtl(Duration.ofMinutes(5))
                                .serializeValuesWith(
                                        RedisSerializationContext
                                                .SerializationPair
                                                .fromSerializer(
                                                        new JacksonJsonRedisSerializer<>(
                                                                objectMapper,
                                                                productSummaryListType
                                                        )
                                                )
                                )
                );

        RedisCacheWriter cacheWriter =
                RedisCacheWriter.create(
                        connectionFactory,
                        configurer -> configurer
                                .batchStrategy(
                                        BatchStrategies.scan(1000)
                                )
                                .immediateWrites()
                );

        return RedisCacheManager
                .builder(cacheWriter)
                .cacheDefaults(defaults)
                .withInitialCacheConfigurations(configurations)
                .disableCreateOnMissingCache()
                .enableStatistics()
                .build();
    }
    @Override
    public CacheErrorHandler errorHandler() {
        return new RedisCacheErrorHandler();
    }
}
