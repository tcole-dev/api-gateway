package org.gateway.core.circuit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.gateway.common.enums.CircuitStatusEnum;
import org.gateway.common.model.RouteDefinition;
import org.gateway.core.bean.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 熔断器管理器：按路由维度管理 CircuitBreaker 实例
 *
 * 核心设计：reconcile diff 更新
 * - 路由全量重建时，熔断器不能重建（需保留 OPEN/HALF_OPEN 状态）
 * - reconcile 对比 routeConfig 的 keySet 与已有熔断器，做增量 diff：
 *   1. 已存在 → 就地更新阈值（不重置状态）
 *   2. 新增 → 创建 CircuitBreaker
 *   3. 删除 → 移除孤儿熔断器
 */
@Slf4j
public class CircuitBreakerManager implements Component {

    private final ConcurrentHashMap<String, CircuitBreaker> circuitBreakers = new ConcurrentHashMap<>();

    /**
     * 路由更新时调用，增量同步熔断器实例
     *
     * @param routeConfig 当前路由表（routeId → RouteDefinition）
     */
    public void reconcile(Map<String, RouteDefinition> routeConfig) {
        // 1. 新增 + 更新阈值
        for (Map.Entry<String, RouteDefinition> entry : routeConfig.entrySet()) {
            String routeId = entry.getKey();
            int newThreshold = entry.getValue().getCircuitBreakerLimit();

            CircuitBreaker existing = circuitBreakers.get(routeId);
            if (existing != null) {
                existing.setErrorThreshold(newThreshold);
            } else {
                circuitBreakers.put(routeId, new CircuitBreaker(newThreshold));
                log.info("[CircuitBreakerManager] 创建熔断器: routeId={}, threshold={}%", routeId, newThreshold);
            }
        }

        // 2. 删除：routeConfig 中已不存在的
        circuitBreakers.keySet().removeIf(routeId -> {
            boolean removed = !routeConfig.containsKey(routeId);
            if (removed) {
                log.info("[CircuitBreakerManager] 移除熔断器: routeId={}", routeId);
            }
            return removed;
        });
    }

    /**
     * 获取指定路由的熔断器
     *
     * @param routeId 路由ID
     * @return CircuitBreaker，不存在时返回 null
     */
    public CircuitBreaker getCircuitBreaker(String routeId) {
        return circuitBreakers.get(routeId);
    }

    /**
     * 判断指定路由是否可放行
     *
     * @param routeId 路由ID
     * @return true 可放行，false 不可放行
     */
    public boolean allowRequest(String routeId) {
        CircuitBreaker cb = circuitBreakers.get(routeId);
        CircuitStatusEnum status = cb != null ? cb.allowRequest() : CircuitStatusEnum.CLOSED;
        return status == CircuitStatusEnum.CLOSED || status == CircuitStatusEnum.HALF_OPEN;
    }

    /**
     * 记录请求结果，供熔断器状态转换使用
     * @param routeId 路由ID
     * @param success 请求是否成功
     * @param originState 原始状态
     */
    public void record(String routeId, boolean success, CircuitStatusEnum originState) {
        CircuitBreaker cb = circuitBreakers.get(routeId);
        if (cb != null) {
            cb.record(success, originState);
        }
    }
}
