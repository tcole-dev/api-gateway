package org.gateway.core.filter.impl;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.gateway.common.config.GatewayConfig;
import org.gateway.common.enums.FilterPhase;
import org.gateway.common.enums.FilterType;
import org.gateway.common.exception.RateLimitExceededException;
import org.gateway.common.model.GatewayRequest;
import org.gateway.common.model.GatewayResponse;
import org.gateway.core.client.RedissonComponent;
import org.gateway.core.filter.AbstractGatewayFilter;
import org.gateway.core.filter.rate.RedisTokenBucketRateLimiter;
import org.gateway.core.filter.rate.TokenBucketRateLimiter;

import lombok.extern.slf4j.Slf4j;

/**
 * 限流过滤器
 * 优先使用分布式令牌桶（Redis + Lua），Redis 不可用时降级为本地令牌桶
 *
 * 职责：判断是否触发限流，触发时抛出 RateLimitExceededException
 * 响应构造：由 ErrorFilter 统一处理
 *
 * 配置来源：RouteDefinition.limit（每秒允许的请求数）
 * 限流粒度：每个路由独立限流，互不影响
 */
@Slf4j
public class RateLimitFilter extends AbstractGatewayFilter {

    /** 分布式限流器（Redis + Lua） */
    private final RedisTokenBucketRateLimiter redisLimiter;

    /** 本地限流器映射（routeId -> TokenBucketRateLimiter），降级方案 */
    private final Map<String, TokenBucketRateLimiter> localLimiters = new ConcurrentHashMap<>();

    /** 是否启用分布式限流 */
    private final boolean distributed;

    /** 突发流量倍数（capacity = rate * burstMultiplier） */
    private static final double BURST_MULTIPLIER = 1.0;

    public RateLimitFilter(RedissonComponent redissonComponent, GatewayConfig config) {
        super("rate-limit", FilterType.RATE_LIMIT, FilterPhase.PRE, 10);
        this.redisLimiter = new RedisTokenBucketRateLimiter(redissonComponent);
        this.distributed = Boolean.TRUE.equals(config.getDistributedRateLimit());
    }

    @Override
    public GatewayResponse preFilter(GatewayRequest request) {
        String routeId = request.getAttribute("routeId");
        int limit = request.getAttribute("limit");

        // 未配置限流或限流阈值为0，跳过限流
        if (limit <= 0) {
            return null;
        }

        long capacity = Math.max(1, (long) (limit * BURST_MULTIPLIER));

        // 根据配置选择限流策略，分布式模式下 Redis 不可用时降级到本地
        boolean allowed;
        if (distributed) {
            try {
                allowed = redisLimiter.tryAcquire(routeId, capacity, limit);
            } catch (RedisTokenBucketRateLimiter.RedisUnavailableException e) {
                log.warn("[{}] Redis限流降级: routeId={}, reason={}", request.getRequestId(), routeId, e.getMessage());
                allowed = tryLocalAcquire(routeId, limit);
            }
        } else {
            allowed = tryLocalAcquire(routeId, limit);
        }

        if (!allowed) {
            log.warn("[{}] 限流触发: routeId={}, limit={}/sec", request.getRequestId(), routeId, limit);
            throw new RateLimitExceededException(routeId, limit);
        }

        return null;
    }

    /**
     * 本地限流器（降级方案）
     */
    private boolean tryLocalAcquire(String routeId, int limit) {
        long capacity = Math.max(1, (long) (limit * BURST_MULTIPLIER));
        TokenBucketRateLimiter limiter = localLimiters.computeIfAbsent(routeId,
                id -> new TokenBucketRateLimiter(capacity, limit));
        return limiter.tryAcquire();
    }

    /**
     * 清理本地限流器（路由更新时调用）
     */
    public void clearLimiters() {
        localLimiters.clear();
    }

    /**
     * 获取指定路由的本地限流器（用于监控）
     */
    public TokenBucketRateLimiter getRateLimiter(String routeId) {
        return localLimiters.get(routeId);
    }
}
