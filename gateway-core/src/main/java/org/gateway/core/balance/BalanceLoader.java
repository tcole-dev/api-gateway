package org.gateway.core.balance;

import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.gateway.common.enums.LoadBalanceStrategy;
import org.gateway.common.model.ServiceInstance;
import org.gateway.core.bean.Component;

/**
 * 负载均衡器
 * 支持轮询、随机、平滑加权轮询三种策略
 * <p>
 * 状态按路由维度隔离，避免不同路由的实例列表相互干扰
 */
public class BalanceLoader implements Component {

    /** 负载均衡策略 */
    private final LoadBalanceStrategy balanceStrategy;

    /** 轮询索引（按路由隔离） */
    private final ConcurrentHashMap<String, AtomicInteger> routeIndex = new ConcurrentHashMap<>();

    /** 平滑加权轮询的权重状态（按路由隔离，instanceId → 当前权重） */
    private final ConcurrentHashMap<String, HashMap<String, Integer>> routeWeightState = new ConcurrentHashMap<>();

    public BalanceLoader(LoadBalanceStrategy balanceStrategy) {
        this.balanceStrategy = balanceStrategy;
    }


    /**
     * 根据负载均衡策略选择实例
     *
     * @param instances 可用实例列表
     * @return 选择的实例
     */
    public ServiceInstance select(List<ServiceInstance> instances) {
        if (instances == null || instances.isEmpty()) {
            return null;
        }

        List<ServiceInstance> healthy = instances.stream()
            .filter(ServiceInstance::isHealthy)
            .toList();

        if (healthy.isEmpty()) {
            return null;
        }

        String routeId = healthy.get(0).getServiceId();

        return switch (balanceStrategy) {
            case ROUND_ROBIN -> roundRobin(routeId, healthy);
            case RANDOM -> random(healthy);
            case WEIGHT_ROUND_ROBIN -> weightRoundRobin(routeId, healthy);
            default -> roundRobin(routeId, healthy);
        };
    }

    /**
     * 轮询
     */
    private ServiceInstance roundRobin(String routeId, List<ServiceInstance> instances) {
        AtomicInteger index = routeIndex.computeIfAbsent(routeId, k -> new AtomicInteger(0));
        return instances.get((index.getAndIncrement() & 0x7FFFFFFF) % instances.size());
    }

    /**
     * 随机
     */
    private ServiceInstance random(List<ServiceInstance> instances) {
        return instances.get((int) (Math.random() * instances.size()));
    }

    /**
     * 平滑加权轮询
     * <p>
     * 算法：各节点加自身权重 → 选最大值 → 减去总权重
     * 保证请求按权重比例均匀分布，不会连续打同一节点
     */
    private ServiceInstance weightRoundRobin(String routeId, List<ServiceInstance> instances) {
        HashMap<String, Integer> weightState = routeWeightState.computeIfAbsent(routeId, k -> new HashMap<>());

        int ansIdx = -1;
        int maxWeight = Integer.MIN_VALUE;
        int totalWeight = 0;

        synchronized (weightState) {
            for (int i = 0; i < instances.size(); i++) {
                ServiceInstance instance = instances.get(i);
                int cw = weightState.merge(instance.getInstanceId(), instance.getWeight(), Integer::sum);
                totalWeight += instance.getWeight();
                if (cw > maxWeight) {
                    ansIdx = i;
                    maxWeight = cw;
                }
            }
            ServiceInstance ans = instances.get(ansIdx);
            weightState.merge(ans.getInstanceId(), -totalWeight, Integer::sum);
            return ans;
        }
    }

    /**
     * 路由更新时重置所有状态，避免旧实例残留脏数据
     */
    public void resetWeightState() {
        routeWeightState.values().forEach(map -> {
            synchronized (map) {
                map.clear();
            }
        });
        routeWeightState.clear();
        routeIndex.clear();
    }
}
