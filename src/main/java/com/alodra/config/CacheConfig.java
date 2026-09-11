package com.alodra.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.time.Duration;

import com.alodra.controller.GlobalExceptionHandler;
import com.alodra.service.ProductService;

/**
 * Backs @Cacheable/@CacheEvict (see ProductService) with Redis instead of the default
 * in-memory ConcurrentMapCacheManager, so cached data is shared across backend instances
 * rather than each one holding its own stale copy.
 *
 * Implements CachingConfigurer (rather than just exposing a standalone CacheErrorHandler
 * @Bean) because that's the only way Spring's cache interceptor actually picks up a
 * custom error handler — AbstractCachingConfiguration only pulls errorHandler() (and
 * cacheManager()/cacheResolver()/keyGenerator()) from a CachingConfigurer bean, it does
 * NOT look up a bare CacheErrorHandler bean on its own. Without this interface, the
 * errorHandler() bean below would sit in the context unused and every Redis outage would
 * still propagate as an unhandled RedisConnectionFailureException.
 */
@Slf4j
@Configuration
@EnableCaching
public class CacheConfig implements CachingConfigurer {

    @Bean
    public RedisCacheManager cacheManager(RedisConnectionFactory connectionFactory) {
        RedisCacheConfiguration defaultConfig = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(Duration.ofMinutes(10))
                .disableCachingNullValues()
                .serializeKeysWith(RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(new GenericJackson2JsonRedisSerializer()));

        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(defaultConfig)
                .build();
    }

    /**
     * CachingConfigurer's own accessor — this is what the cache interceptor actually
     * calls to resolve the cache manager. RedisCacheManager still exists as its own
     * @Bean above (unchanged, so anything else in the app that autowires
     * RedisCacheManager/CacheManager directly keeps working); this just also routes it
     * through the CachingConfigurer contract by delegating to that bean.
     */
    @Override
    public CacheManager cacheManager() {
        return cacheManager(redisConnectionFactory);
    }

    private final RedisConnectionFactory redisConnectionFactory;

    public CacheConfig(RedisConnectionFactory redisConnectionFactory) {
        this.redisConnectionFactory = redisConnectionFactory;
    }

    /**
     * Same "fail open" stance as RateLimitFilter: if Redis is unreachable, a cache
     * get/put/evict must not fail the request — the annotated method (e.g.
     * ProductService#getBySlug) just runs uncached for that call, hitting Postgres
     * directly, instead of the RedisConnectionFailureException propagating up to
     * GlobalExceptionHandler and 500ing an otherwise-healthy request.
     */
    @Override
    @Bean
    public CacheErrorHandler errorHandler() {
        return new CacheErrorHandler() {
            @Override
            public void handleCacheGetError(RuntimeException exception, Cache cache, Object key) {
                log.warn("Cache GET failed for cache='{}' key='{}', falling back to source: {}",
                        cache.getName(), key, exception.getMessage());
            }

            @Override
            public void handleCachePutError(RuntimeException exception, Cache cache, Object key, Object value) {
                log.warn("Cache PUT failed for cache='{}' key='{}': {}",
                        cache.getName(), key, exception.getMessage());
            }

            @Override
            public void handleCacheEvictError(RuntimeException exception, Cache cache, Object key) {
                log.warn("Cache EVICT failed for cache='{}' key='{}': {}",
                        cache.getName(), key, exception.getMessage());
            }

            @Override
            public void handleCacheClearError(RuntimeException exception, Cache cache) {
                log.warn("Cache CLEAR failed for cache='{}': {}", cache.getName(), exception.getMessage());
            }
        };
    }
}
