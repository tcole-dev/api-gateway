package org.gateway.admin.service;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.gateway.admin.entity.GatewayRoute;
import org.gateway.admin.entity.GatewayServiceInstance;
import org.gateway.admin.mapper.GatewayRouteMapper;
import org.gateway.admin.mapper.GatewayServiceInstanceMapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Redis 同步服务
 * 将数据库中的路由配置同步到 Redis，供网关核心读取
 *
 * Redis 数据结构（与 core 模块 RouteManager 对应）：
 * - ROUTE:LIST (Hash)  → key=routeId, value=RouteDefinition JSON
 * - ROUTE:UPDATE (PubSub) → 发布消息通知网关核心热更新
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RedisSyncService {

    private static final String ROUTE_LIST_KEY = "ROUTE:LIST";
    private static final String ROUTE_UPDATE_TOPIC = "ROUTE:UPDATE";

    private final StringRedisTemplate redisTemplate;
    private final GatewayRouteMapper routeMapper;
    private final GatewayServiceInstanceMapper instanceMapper;

    /**
     * 全量同步路由到 Redis
     *
     * @return 同步的路由数量
     */
    public int syncRoutes() {
        // 1. 查询所有启用的路由
        List<GatewayRoute> routes = routeMapper.selectList(
                new LambdaQueryWrapper<GatewayRoute>().eq(GatewayRoute::getEnabled, true)
        );

        // 2. 查询所有实例，按 routeId 分组
        List<GatewayServiceInstance> allInstances = instanceMapper.selectList(null);
        Map<String, List<GatewayServiceInstance>> instanceMap = new HashMap<>();
        for (GatewayServiceInstance inst : allInstances) {
            instanceMap.computeIfAbsent(inst.getRouteId(), k -> new ArrayList<>()).add(inst);
        }

        // 3. 清空旧数据
        redisTemplate.delete(ROUTE_LIST_KEY);

        // 4. 写入新数据
        Map<String, String> routeData = new HashMap<>();
        for (GatewayRoute route : routes) {
            Map<String, Object> routeJson = buildRouteDefinition(route, instanceMap.get(route.getRouteId()));
            routeData.put(route.getRouteId(), JSON.toJSONString(routeJson));
        }

        if (!routeData.isEmpty()) {
            redisTemplate.opsForHash().putAll(ROUTE_LIST_KEY, routeData);
        }

        // 5. 发布更新通知
        redisTemplate.convertAndSend(ROUTE_UPDATE_TOPIC, "FULL_SYNC");

        log.info("路由已同步到 Redis，共 {} 条", routeData.size());
        return routeData.size();
    }

    /**
     * 构建与 core 模块 RouteDefinition 兼容的 JSON 结构
     */
    private Map<String, Object> buildRouteDefinition(GatewayRoute route, List<GatewayServiceInstance> instances) {
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("enabled", route.getEnabled());
        def.put("routeId", route.getRouteId());
        def.put("path", route.getPath());
        def.put("order", route.getSortOrder());
        def.put("limit", route.getLimitRate());
        def.put("circuitBreakerLimit", route.getCircuitBreakerLimit());

        // authPaths
        if (route.getAuthPaths() != null && !route.getAuthPaths().isBlank()) {
            def.put("authPaths", JSON.parseArray(route.getAuthPaths(), String.class));
        }

        // 认证模式（core 缺省 PASS_THROUGH，仅 INLINE 需显式下发）
        if (route.getAuthMode() != null && !route.getAuthMode().isBlank()) {
            def.put("authMode", route.getAuthMode());
        }

        // 服务发现绑定：core 侧该路由实例由 Nacos 快照提供，静态实例仅作兜底
        if (route.getDiscoveryServiceId() != null && !route.getDiscoveryServiceId().isBlank()) {
            def.put("discoveryServiceId", route.getDiscoveryServiceId());
        }

        // serviceInstances
        List<Map<String, Object>> instList = new ArrayList<>();
        if (instances != null) {
            for (GatewayServiceInstance inst : instances) {
                Map<String, Object> instMap = new LinkedHashMap<>();
                instMap.put("instanceId", inst.getInstanceId());
                instMap.put("serviceId", route.getRouteId());
                instMap.put("host", inst.getHost());
                instMap.put("port", inst.getPort());
                instMap.put("weight", inst.getWeight());
                instMap.put("healthy", inst.getHealthy());
                instMap.put("scheme", inst.getScheme());
                instList.add(instMap);
            }
        }
        def.put("serviceInstances", instList);

        return def;
    }

    /**
     * 检查 Redis 连接状态
     */
    public boolean isRedisConnected() {
        try {
            String pong = redisTemplate.getConnectionFactory().getConnection().ping();
            return "PONG".equals(pong);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 获取已发布的路由数量
     */
    public long getPublishedCount() {
        Long count = redisTemplate.opsForHash().size(ROUTE_LIST_KEY);
        return count != null ? count : 0;
    }
}
