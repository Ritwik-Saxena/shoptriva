package com.shoptriva.common.cache;

import lombok.extern.slf4j.Slf4j;

import org.springframework.cache.Cache;
import org.springframework.cache.interceptor.CacheErrorHandler;

@Slf4j
public class RedisCacheErrorHandler
        implements CacheErrorHandler {

    @Override
    public void handleCacheGetError(
            RuntimeException exception,
            Cache cache,
            Object key
    ) {

        log.warn(
                "Cache GET failed. Cache: {}, key: {}, error: {}",
                cache.getName(),
                key,
                exception.getClass().getSimpleName()
        );

        // Treat failure as a cache miss.
        // Continue to MySQL.
    }

    @Override
    public void handleCachePutError(
            RuntimeException exception,
            Cache cache,
            Object key,
            Object value
    ) {

        log.warn(
                "Cache PUT failed. Cache: {}, key: {}, error: {}",
                cache.getName(),
                key,
                exception.getClass().getSimpleName()
        );
    }

    @Override
    public void handleCacheEvictError(
            RuntimeException exception,
            Cache cache,
            Object key
    ) {

        log.error(
                "Cache eviction failed. Cache: {}, key: {}",
                cache.getName(),
                key,
                exception
        );
    }

    @Override
    public void handleCacheClearError(
            RuntimeException exception,
            Cache cache
    ) {

        log.error(
                "Cache clear failed. Cache: {}",
                cache.getName(),
                exception
        );
    }
}
