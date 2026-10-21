package org.gateway.core.router;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.gateway.common.config.GatewayConfig;
import org.gateway.common.model.RouteDefinition;
import org.gateway.common.model.ServiceInstance;
import org.gateway.common.utils.YamlUtil;
import org.gateway.core.bean.BeanContainer;
import org.gateway.core.bean.Component;
import org.gateway.core.balance.BalanceLoader;
import org.gateway.core.circuit.CircuitBreakerManager;
import org.gateway.core.filter.FilterChain;
import org.gateway.core.client.RedissonComponent;
import org.redisson.api.RMap;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import lombok.extern.slf4j.Slf4j;

@Slf4j
public class RouteManager implements Component {
    private static final String ROUTE_UPDATE = "ROUTE:UPDATE";
    private static final String ROUTE_LIST = "ROUTE:LIST";

    // 内存中维护的路由表（routeId -> 原始定义）
    private final Map<String, RouteDefinition> routeMap = new HashMap<>();

    // 预编译后的只读快照，按优先级+路径精度排序
    private volatile List<CompiledRoute> compiledRoutes = new ArrayList<>();

    // 兜底路由（主路由表未命中时最后尝试），编译结果同样按精度排序
    private volatile List<CompiledRoute> fallbackRoutes = new ArrayList<>();

    // Nacos 实例快照（service -> instances），由 DiscoveryManager 推送维护
    private volatile Map<String, List<ServiceInstance>> discoverySnapshot = Map.of();

    // Redis客户端
    private RedissonClient redissonClient;
    private RTopic routeTopic;


    public RouteManager(RedissonComponent redissonComponent) {
        if (redissonComponent == null || redissonComponent.getClient() == null) {
            loadLocalRoutes();
        } else {
            // 先从本地加载路由，保证即使Redis拉取失败也有路由可用
            loadLocalRoutes();
            this.redissonClient = redissonComponent.getClient();
            this.routeTopic = redissonClient.getTopic(ROUTE_UPDATE, StringCodec.INSTANCE);
            updateRoute(); // 启动时订阅路由更新，覆盖本地路由表
        }
        loadFallbackRoutes();
    }

    /**
     * 路由表排序 + 预编译。
     * 排序规则：
     * 1. 优先级 order 数值越大优先级越高
     * 2. 路径越精确越靠前，精确段多 > 精确段少 > 含 * > 含 **
     */
    private List<CompiledRoute> routeSort(Map<String, RouteDefinition> routeMap) {
        List<CompiledRoute> list = new ArrayList<>();
        for (RouteDefinition def : routeMap.values()) {
            try {
                list.add(CompiledRoute.compile(def));
            } catch (IllegalArgumentException e) {
                log.warn("跳过无效路由 {}: {}", def.getRouteId(), e.getMessage());
            }
        }

        Collections.sort(list,
            Comparator.comparingInt((CompiledRoute r) -> r.getDefinition().getOrder()).reversed()
                  .thenComparing(this::comparePathPrecision)
        );
        return list;
    }

    /**
     * 比较路径精细度：越精细越靠前
     * 逐段比较：LITERAL(0) > SINGLE(1) > MULTI(2)，数值小的优先
     * @param r1 路由1
     * @param r2 路由2
     * @return r1更精确返回负数，r2更精确返回正数，相同返回0
     */
    private int comparePathPrecision(CompiledRoute r1, CompiledRoute r2) {
        CompiledRoute.Segment[] s1 = r1.getSegments();
        CompiledRoute.Segment[] s2 = r2.getSegments();

        // 1. 段数多的更精确
        if (s1.length != s2.length) {
            return Integer.compare(s2.length, s1.length);
        }

        // 2. 逐段比较类型优先级
        for (int i = 0; i < s1.length; i++) {
            int p1 = segmentPriority(s1[i]);
            int p2 = segmentPriority(s2[i]);
            if (p1 != p2) {
                return Integer.compare(p2, p1);
            }
        }

        // 3. 完全相同 → 按原始路径字符串排序
        return r1.getDefinition().getPath().compareTo(r2.getDefinition().getPath());
    }

    private int segmentPriority(CompiledRoute.Segment seg) {
        return switch (seg.getType()) {
            case LITERAL -> 0;
            case SINGLE  -> 1;
            case MULTI   -> 2;
        };
    }


    // ==================== 路由更新 ====================

    private void updateRoute() {
        updateRouteFromRedis();

        this.routeTopic.addListener(String.class, (channel, message) -> {
            log.info("收到路由更新消息：{}，开始更新路由表", message);
            updateRouteFromRedis();
        });
    }

    private void updateRouteFromRedis() {
        synchronized (this.routeMap) {
            RMap<String, String> redisMap = redissonClient.getMap(ROUTE_LIST, StringCodec.INSTANCE);
            Map<String, String> data = redisMap.readAllMap();
            this.routeMap.clear();

            for (Map.Entry<String, String> entry : data.entrySet()) {
                RouteDefinition route = RouteDefinition.fromJson(entry.getValue());
                this.routeMap.put(entry.getKey(), route);
            }

            rebuild();
            log.info("路由表已从Redis更新，当前路由数量：{}", this.compiledRoutes.size());
        }
    }

    private void loadLocalRoutes() {
        log.info("开始加载本地路由...");

        Map<String, RouteDefinition> testRoutes = YamlUtil.loadRouteMap(BeanContainer.getBean(GatewayConfig.class).getLocalRoute());

        this.routeMap.clear();
        this.routeMap.putAll(testRoutes);
        rebuild();

        log.info("本地路由已加载，当前路由数量：{}", this.compiledRoutes.size());
    }

    /**
     * 加载兜底路由（GatewayConfig.yaml → nacos.fallbackRoutes），主路由未命中时才会匹配。
     */
    private void loadFallbackRoutes() {
        GatewayConfig config = BeanContainer.getBean(GatewayConfig.class);
        GatewayConfig.NacosConfig nacos = config.getNacos();
        List<CompiledRoute> fallback = new ArrayList<>();
        if (nacos != null && nacos.getFallbackRoutes() != null) {
            for (RouteDefinition def : nacos.getFallbackRoutes()) {
                if (def == null || def.getRouteId() == null) {
                    continue;
                }
                try {
                    fallback.add(CompiledRoute.compile(def));
                    log.info("已加载兜底路由 {} path={}", def.getRouteId(), def.getPath());
                } catch (IllegalArgumentException e) {
                    log.warn("跳过无效兜底路由 {}: {}", def.getRouteId(), e.getMessage());
                }
            }
        }
        this.fallbackRoutes = Collections.unmodifiableList(fallback);
    }


    // ==================== 服务发现（Nacos） ====================

    /**
     * 应用注册中心实例快照（由 DiscoveryManager 推送）。
     * <p>
     * 对配置了 discoveryServiceId 的路由，实例列表替换为快照中的健康实例；
     * 快照中该服务不可用（或为空）时保留原有静态实例兜底，不产生可用性歧断。
     * 路由本身来自 Redis/本地文件，替换只发生在实例上，路由表重新编译排序。
     */
    public void applyDiscoveredSnapshot(Map<String, List<ServiceInstance>> snapshot) {
        synchronized (this.routeMap) {
            this.discoverySnapshot = snapshot == null ? Map.of() : snapshot;
            rebuild();
            log.info("实例快照已应用（discoveryServiceId 绑定的路由已刷新实例列表）");
        }
    }

    /**
     * 当前服务发现快照
     */
    public Map<String, List<ServiceInstance>> getDiscoverySnapshot() {
        return discoverySnapshot;
    }

    /**
     * 应用合并服务发现实例后的完整重编译。
     * 路由定义中 discoveryServiceId 非空且快照中有该服务的健康实例 → 覆盖实例列表。
     */
    private void rebuild() {
        Map<String, RouteDefinition> effective = new HashMap<>();
        for (Map.Entry<String, RouteDefinition> entry : routeMap.entrySet()) {
            RouteDefinition def = entry.getValue();
            RouteDefinition merged = applyDiscovery(def);
            effective.put(entry.getKey(), merged);
        }

        this.compiledRoutes = routeSort(effective);
        BalanceLoader bl = BeanContainer.getBean(BalanceLoader.class);
        if (bl != null) bl.resetWeightState();
        FilterChain fc = BeanContainer.getBean(FilterChain.class);
        if (fc != null) fc.clearRateLimiters();
        CircuitBreakerManager cbm = BeanContainer.getBean(CircuitBreakerManager.class);
        if (cbm != null) cbm.reconcile(effective);
    }

    /**
     * 将发现的实例合并到路由定义（返回合并副本，不改原对象）
     */
    private RouteDefinition applyDiscovery(RouteDefinition def) {
        if (def.getDiscoveryServiceId() == null || def.getDiscoveryServiceId().isBlank()) {
            return def;
        }
        List<ServiceInstance> discovered = discoverySnapshot.get(def.getDiscoveryServiceId());
        RouteDefinition copy = copyDefinition(def);
        if (discovered != null && !discovered.isEmpty()) {
            // 只选用健康实例，作为该路由的实时实例列表
            List<ServiceInstance> healthy = new ArrayList<>(discovered.stream()
                    .filter(ServiceInstance::isHealthy)
                    .toList());
            log.debug("[发现] 路由 {} 绑定服务 {}，快照 {} 条，健康 {} 条",
                    def.getRouteId(), def.getDiscoveryServiceId(), discovered.size(), healthy.size());
            if (!healthy.isEmpty()) {
                copy.setServiceInstances(healthy);
            }
            // 快照存在但无健康实例 → 保持原实例列表兜底，由调用方处理不可用
        } else {
            log.debug("[发现] 路由 {} 绑定服务 {} 无快照，静态实例兜底",
                    def.getRouteId(), def.getDiscoveryServiceId());
        }
        return copy;
    }

    /**
     * 浅拷贝路由定义（实例列表引用替换由调用方完成）
     */
    private static RouteDefinition copyDefinition(RouteDefinition def) {
        RouteDefinition copy = new RouteDefinition();
        copy.setEnabled(def.isEnabled());
        copy.setRouteId(def.getRouteId());
        copy.setPath(def.getPath());
        copy.setServiceInstances(def.getServiceInstances());
        copy.setOrder(def.getOrder());
        copy.setLimit(def.getLimit());
        copy.setAuthPaths(def.getAuthPaths());
        copy.setCircuitBreakerLimit(def.getCircuitBreakerLimit());
        copy.setDiscoveryServiceId(def.getDiscoveryServiceId());
        copy.setAuthMode(def.getAuthMode());
        copy.setStreaming(def.getStreaming());
        return copy;
    }


    // ==================== 路由匹配 ====================

    /**
     * 获取当前路由表（供 BeanContainer 初始化熔断器使用）
     */
    public Map<String, RouteDefinition> getRouteMap() {
        return this.routeMap;
    }

    /**
     * @param path 请求路径，如 /api/user/123
     * @return 匹配到的路由定义，未匹配返回 null
     */
    public RouteDefinition matchRoute(String path) {
        List<CompiledRoute> snapshot = this.compiledRoutes;
        String[] pathSegments = path.split("/");

        for (CompiledRoute compiled : snapshot) {
            if (compiled.match(pathSegments)) {
                return compiled.getDefinition();
            }
        }

        // 兜底路由：主路由表未命中时最后尝试（通常为 /** 通配）
        List<CompiledRoute> fallback = this.fallbackRoutes;
        for (CompiledRoute compiled : fallback) {
            if (compiled.match(pathSegments)) {
                return compiled.getDefinition();
            }
        }
        return null;
    }
}
