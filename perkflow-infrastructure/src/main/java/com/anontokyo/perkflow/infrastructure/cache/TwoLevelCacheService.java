package com.anontokyo.perkflow.infrastructure.cache;

import com.alibaba.fastjson.JSON;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.anontokyo.perkflow.infrastructure.utils.RedisUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationAdapter;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 缓存基础设施：
 *  - 两级缓存（Caffeine L1 + Redis L2）只用于 ActivityPrizeSnapshot：高频读、低变更、每次抽奖必需；
 *  - 其余配置类数据（activity 等）走 {@link #getRedisCache} 单级 Redis，避免为多实例本地缓存失效引入广播机制；
 *  - null 占位防止不存在配置的反复穿透。
 * 一致性边界：快照视为短 TTL 的最终一致读（TTL 内可能读到旧版本）；运营变更需等 TTL 过期生效。
 */
@Component
public class TwoLevelCacheService {

    private static final String NULL_VALUE = "__NULL__";

    private Logger logger = LoggerFactory.getLogger(TwoLevelCacheService.class);

    @Resource
    private RedisUtil redisUtil;

    @Resource
    private CacheConfigProperties cacheConfigProperties;

    private Cache<String, Object> snapshotLocalCache;
    private Cache<String, Object> activityLocalCache;
    private final AtomicLong activityCacheVersion = new AtomicLong(0L);
    private final Object activityCacheLock = new Object();

    @PostConstruct
    public void init() {
        CacheConfigProperties.TwoLayerConfig config = cacheConfigProperties.getActivityPrizeSnapshot();
        snapshotLocalCache = Caffeine.newBuilder()
                .expireAfterWrite(config.getLocalExpireSeconds(), TimeUnit.SECONDS)
                .maximumSize(config.getLocalMaxSize())
                .build();
        activityLocalCache = Caffeine.newBuilder()
                .expireAfterWrite(15L, TimeUnit.SECONDS)
                .maximumSize(10000L)
                .build();
    }

    /**
     * 两级缓存读取（仅 ActivityPrizeSnapshot 使用）。
     */
    public <T> T getActivityPrizeSnapshotCache(String cacheKey, Class<T> clazz, Supplier<T> loader) {
        CacheConfigProperties.TwoLayerConfig config = cacheConfigProperties.getActivityPrizeSnapshot();

        T localValue = getLocalValue(snapshotLocalCache, cacheKey, clazz);
        if (localValue != null) {
            return localValue;
        }

        RedisValue<T> redisValue = getRedisValue(cacheKey, clazz);
        if (redisValue.isHit()) {
            putLocalValue(snapshotLocalCache, cacheKey, redisValue.getValue());
            return redisValue.getValue();
        }
        if (redisValue.isNullPlaceholder()) {
            return null;
        }

        synchronized (this) {
            localValue = getLocalValue(snapshotLocalCache, cacheKey, clazz);
            if (localValue != null) {
                return localValue;
            }
            redisValue = getRedisValue(cacheKey, clazz);
            if (redisValue.isHit()) {
                putLocalValue(snapshotLocalCache, cacheKey, redisValue.getValue());
                return redisValue.getValue();
            }
            if (redisValue.isNullPlaceholder()) {
                return null;
            }

            T sourceValue = loader.get();
            if (sourceValue == null) {
                putNullPlaceholder(cacheKey, config.getNullRedisExpireSeconds());
                return null;
            }
            putLocalValue(snapshotLocalCache, cacheKey, sourceValue);
            writeRedis(cacheKey, sourceValue, nextRedisExpireSeconds(
                    config.getRedisExpireSeconds(), config.getRedisExpireJitterSeconds()));
            return sourceValue;
        }
    }

    /**
     * 活动配置两级缓存读取（短 TTL Caffeine L1 + Redis L2）：
     * L1 命中完全无锁；L1 未命中回源后在 activityCacheLock 内校验版本戳，防止并发活动关闭后将旧值回填至 L2 或 L1。
     */
    public <T> T getActivityCache(String cacheKey, Class<T> clazz,
            CacheConfigProperties.SingleLayerConfig config, Supplier<T> loader) {
        T localValue = getLocalValue(activityLocalCache, cacheKey, clazz);
        if (localValue != null) {
            return localValue;
        }
        long versionBeforeRead = activityCacheVersion.get();
        RedisValue<T> redisValue = getRedisValue(cacheKey, clazz);
        if (redisValue.isHit()) {
            synchronized (activityCacheLock) {
                if (activityCacheVersion.get() == versionBeforeRead) {
                    putLocalValue(activityLocalCache, cacheKey, redisValue.getValue());
                }
            }
            return redisValue.getValue();
        }
        if (redisValue.isNullPlaceholder()) {
            return null;
        }

        T sourceValue = loader.get();
        synchronized (activityCacheLock) {
            if (activityCacheVersion.get() != versionBeforeRead) {
                return sourceValue;
            }
            if (sourceValue == null) {
                putNullPlaceholder(cacheKey, config.getNullRedisExpireSeconds());
                return null;
            }
            writeRedis(cacheKey, sourceValue,
                    nextRedisExpireSeconds(config.getRedisExpireSeconds(), config.getRedisExpireJitterSeconds()));
            putLocalValue(activityLocalCache, cacheKey, sourceValue);
            return sourceValue;
        }
    }

    /**
     * Redis 单级缓存读取（活动等低频配置）。
     */
    public <T> T getRedisCache(String cacheKey, Class<T> clazz,
            CacheConfigProperties.SingleLayerConfig config, Supplier<T> loader) {
        RedisValue<T> redisValue = getRedisValue(cacheKey, clazz);
        if (redisValue.isHit()) {
            return redisValue.getValue();
        }
        if (redisValue.isNullPlaceholder()) {
            return null;
        }

        T sourceValue = loader.get();
        if (sourceValue == null) {
            putNullPlaceholder(cacheKey, config.getNullRedisExpireSeconds());
            return null;
        }
        writeRedis(cacheKey, sourceValue,
                nextRedisExpireSeconds(config.getRedisExpireSeconds(), config.getRedisExpireJitterSeconds()));
        return sourceValue;
    }

    public void evictActivityPrizeSnapshotCache(String cacheKey) {
        // 配置事务提交前不清缓存，防止其它请求从旧的已提交行重建缓存。
        afterCommit(() -> evict(cacheKey));
    }

    public void evictActivityCache(String cacheKey) {
        afterCommit(() -> {
            // 先删 Redis L2，再递增版本号并失效 L1，防止并发读在版本递增后、Redis 删除前命中旧 L2 并回填 L1。
            synchronized (activityCacheLock) {
                try {
                    redisUtil.delStringKey(cacheKey);
                } catch (Exception e) {
                    logger.warn("invalidate redis cache failed, key:{}", cacheKey, e);
                }
                activityCacheVersion.incrementAndGet();
                if (activityLocalCache != null && cacheKey != null) {
                    try {
                        activityLocalCache.invalidate(cacheKey);
                    } catch (Exception e) {
                        logger.warn("invalidate activity local cache failed, key:{}", cacheKey, e);
                    }
                }
            }
        });
    }

    private void afterCommit(Runnable invalidation) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // 只在本次提交成功后失效；回滚保留与数据库旧版本一致的缓存。
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronizationAdapter() {
                @Override
                public void afterCommit() {
                    invalidation.run();
                }
            });
        } else {
            // 无外层事务的写入已经完成，沿用即时失效。
            invalidation.run();
        }
    }

    private void evict(String cacheKey) {
        if (cacheKey == null) {
            return;
        }
        try {
            snapshotLocalCache.invalidate(cacheKey);
        } catch (Exception e) {
            logger.warn("invalidate local cache failed, key:{}", cacheKey, e);
        }
        try {
            redisUtil.delStringKey(cacheKey);
        } catch (Exception e) {
            logger.warn("invalidate redis cache failed, key:{}", cacheKey, e);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T getLocalValue(Cache<String, Object> localCache, String cacheKey, Class<T> clazz) {
        try {
            Object localValue = localCache.getIfPresent(cacheKey);
            if (localValue == null) {
                return null;
            }
            if (clazz.isInstance(localValue)) {
                return (T) localValue;
            }
            localCache.invalidate(cacheKey);
        } catch (Exception e) {
            logger.warn("read local cache failed, key:{}", cacheKey, e);
        }
        return null;
    }

    private <T> RedisValue<T> getRedisValue(String cacheKey, Class<T> clazz) {
        String cacheValue = redisUtil.get(cacheKey);
        if (cacheValue == null || cacheValue.length() == 0) {
            return RedisValue.miss();
        }
        if (NULL_VALUE.equals(cacheValue)) {
            return RedisValue.nullPlaceholder();
        }
        T value = JSON.parseObject(cacheValue, clazz);
        if (value == null) {
            redisUtil.delStringKey(cacheKey);
            return RedisValue.miss();
        }
        return RedisValue.hit(value);
    }

    private void writeRedis(String cacheKey, Object value, long ttlSeconds) {
        try {
            redisUtil.setWithExpire(cacheKey, JSON.toJSONString(value), ttlSeconds);
        } catch (Exception e) {
            // 回写失败不阻断主流程：下次 miss 会重试回源
            logger.error("write redis cache failed, key:{}", cacheKey, e);
        }
    }

    private void putNullPlaceholder(String cacheKey, long nullRedisExpireSeconds) {
        try {
            redisUtil.setWithExpire(cacheKey, NULL_VALUE, nullRedisExpireSeconds);
        } catch (Exception e) {
            logger.error("write redis null cache failed, key:{}", cacheKey, e);
        }
    }

    private void putLocalValue(Cache<String, Object> localCache, String cacheKey, Object value) {
        try {
            localCache.put(cacheKey, value);
        } catch (Exception e) {
            logger.warn("write local cache failed, key:{}", cacheKey, e);
        }
    }

    private long nextRedisExpireSeconds(long baseExpireSeconds, long jitterSeconds) {
        if (jitterSeconds <= 0) {
            return baseExpireSeconds;
        }
        return baseExpireSeconds + ThreadLocalRandom.current().nextLong(jitterSeconds + 1L);
    }

    private static class RedisValue<T> {
        private final boolean hit;
        private final boolean nullPlaceholder;
        private final T value;

        private RedisValue(boolean hit, boolean nullPlaceholder, T value) {
            this.hit = hit;
            this.nullPlaceholder = nullPlaceholder;
            this.value = value;
        }

        private static <T> RedisValue<T> hit(T value) {
            return new RedisValue<>(true, false, value);
        }

        private static <T> RedisValue<T> nullPlaceholder() {
            return new RedisValue<>(false, true, null);
        }

        private static <T> RedisValue<T> miss() {
            return new RedisValue<>(false, false, null);
        }

        private boolean isHit() {
            return hit;
        }

        private boolean isNullPlaceholder() {
            return nullPlaceholder;
        }

        private T getValue() {
            return value;
        }
    }
}
