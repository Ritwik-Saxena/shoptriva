package com.shoptriva.common.cache;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        name = "shoptriva.cache.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class CatalogCacheInvalidationListener {

    private final CacheManager cacheManager;

    @TransactionalEventListener(
            phase = TransactionPhase.AFTER_COMMIT
    )
    public void invalidate(
            CatalogCacheInvalidationEvent event
    ) {

        try {

            Cache cache = cacheManager.getCache(
                    event.cacheName()
            );

            if (cache == null) {

                log.warn(
                        "Cache not configured: {}",
                        event.cacheName()
                );

                return;
            }

            // Immediate eviction, not deferred again
            // through transaction-aware cache decoration.
            cache.evictIfPresent(event.key());

        } catch (RuntimeException exception) {

            // Database has already committed.
            // Do not propagate the Redis failure.
            log.error(
                    "Post-commit cache eviction failed. " +
                            "Cache: {}, key: {}",
                    event.cacheName(),
                    event.key(),
                    exception
            );
        }
    }
}
