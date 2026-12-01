package com.shoptriva.common.cache;

public record CatalogCacheInvalidationEvent(
        String cacheName,
        String key
) {
}
