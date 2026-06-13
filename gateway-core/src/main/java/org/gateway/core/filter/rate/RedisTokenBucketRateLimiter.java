package org.gateway.core.filter.rate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import org.gateway.core.client.RedissonComponent;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;

import lombok.extern.slf4j.Slf4j;

/**
 * 分布式令牌桶限流器（Redis + Lua）
 *
 * 基于 Redis Hash 存储令牌桶状态，Lua 脚本原子执行 读取→补充→扣减→写回
 * 多网关实例共享同一份令牌桶状态，实现分布式限流
 *
 * Redis 数据结构：
 * Key:   rate_limiter:{routeId}
 * Field: tokens      → 当前剩余令牌数（浮点数）
 * Field: last_refill  → 上次填充时间戳（毫秒）
 */
@Slf4j
public class RedisTokenBucketRateLimiter {

    private final RedissonComponent redissonComponent;

    /** Lua 脚本内容（从 classpath:lua/rate_limiter.lua 加载） */
    private static final String LUA_SCRIPT;

    private static final String KEY_PREFIX = "rate_limiter:";

    static {
        LUA_SCRIPT = loadLuaScript("lua/rate_limiter.lua");
    }

    public RedisTokenBucketRateLimiter(RedissonComponent redissonComponent) {
        this.redissonComponent = redissonComponent;
    }

    /**
     * 尝试获取令牌
     *
     * @param routeId  路由ID
     * @param capacity 桶容量
     * @param rate     每秒填充速率
     * @return true=放行, false=拒绝
     * @throws RedisUnavailableException Redis 不可用时抛出，由调用方决定降级策略
     */
    public boolean tryAcquire(String routeId, long capacity, double rate) {
        return tryAcquire(routeId, capacity, rate, 1);
    }

    /**
     * 尝试获取指定数量的令牌
     *
     * @param routeId   路由ID
     * @param capacity  桶容量
     * @param rate      每秒填充速率
     * @param requested 请求的令牌数
     * @return true=放行, false=拒绝
     * @throws RedisUnavailableException Redis 不可用时抛出
     */
    public boolean tryAcquire(String routeId, long capacity, double rate, int requested) {
        RedissonClient client = redissonComponent.getClient();
        if (client == null) {
            throw new RedisUnavailableException("RedissonClient not initialized");
        }

        String key = KEY_PREFIX + routeId;
        long nowMs = System.currentTimeMillis();

        try {
            RScript script = client.getScript();
            List<Long> result = script.eval(
                    RScript.Mode.READ_WRITE,
                    LUA_SCRIPT,
                    RScript.ReturnType.MULTI,
                    Arrays.asList(key),
                    capacity, (long) rate, nowMs, requested
            );

            long allowed = result.get(0);
            long remaining = result.get(1);

            if (allowed == 0) {
                log.debug("[分布式限流] 拒绝: routeId={}, remaining={}", routeId, remaining);
            }

            return allowed == 1;
        } catch (Exception e) {
            // Redis 不可用，抛出异常供调用方降级
            throw new RedisUnavailableException("Redis eval failed: " + e.getMessage(), e);
        }
    }

    /**
     * 从 classpath 加载 Lua 脚本文件
     */
    private static String loadLuaScript(String path) {
        try (InputStream is = RedisTokenBucketRateLimiter.class.getClassLoader().getResourceAsStream(path)) {
            if (is == null) {
                throw new IllegalStateException("Lua script not found on classpath: " + path);
            }
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load Lua script: " + path, e);
        }
    }

    /**
     * Redis 不可用异常（运行时异常，供调用方捕获并降级）
     */
    public static class RedisUnavailableException extends RuntimeException {
        public RedisUnavailableException(String message) {
            super(message);
        }

        public RedisUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
