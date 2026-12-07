package com.anontokyo.lottery.infrastructure.utils;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

@Component
public class RedisUtil {

    private static final DefaultRedisScript<Long> DELETE_IF_VALUE_EQUALS_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then "
                    + "return redis.call('del', KEYS[1]); end return 0",
            Long.class);

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /**
     * 释放带属主标记的锁：仅在 key 值与 token 匹配时原子删除，防止误删他人锁。
     */
    public boolean deleteIfValueEquals(String key, String token) {
        Long result = stringRedisTemplate.execute(DELETE_IF_VALUE_EQUALS_SCRIPT, Collections.singletonList(key), token);
        return result != null && result == 1L;
    }

    public boolean setIfAbsent(String key, String value) {
        return Boolean.TRUE.equals(stringRedisTemplate.opsForValue().setIfAbsent(key, value));
    }

    public boolean setIfAbsent(String key, String value, long expireSeconds) {
        if (expireSeconds <= 0) {
            return setIfAbsent(key, value);
        }
        return Boolean.TRUE.equals(
                stringRedisTemplate.opsForValue().setIfAbsent(key, value, expireSeconds, TimeUnit.SECONDS));
    }

    public String get(String key) {
        return stringRedisTemplate.opsForValue().get(key);
    }

    public void setWithExpire(String key, String value, long expireSeconds) {
        if (expireSeconds <= 0) {
            stringRedisTemplate.opsForValue().set(key, value);
            return;
        }
        stringRedisTemplate.opsForValue().set(key, value, expireSeconds, TimeUnit.SECONDS);
    }

    public void delStringKey(String key) {
        stringRedisTemplate.delete(key);
    }
}
