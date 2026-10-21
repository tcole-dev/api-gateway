package org.gateway.core.discovery;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.gateway.common.config.GatewayConfig;
import org.gateway.common.model.ServiceInstance;
import org.gateway.core.bean.BeanContainer;
import org.gateway.core.bean.Component;
import org.gateway.core.router.RouteManager;

import lombok.extern.slf4j.Slf4j;

/**
 * 服务发现管理器
 * <p>
 * 按配置的间隔轮询 Nacos，维护 service → instances 全量快照，
 * 快照发送变化时推送给 RouteManager 重建路由表：
 * - keepStaleSnapshot=true：Nacos 短暂不可达时沿用上次成功快照
 * - 首次拉取成功前不覆盖静态实例（serviceInstances 兜底）
 */
@Slf4j
public class DiscoveryManager implements Component {

    private final GatewayConfig.NacosConfig config;

    private final NacosDiscoveryClient client;

    /** 定时轮询线程 */
    private volatile ScheduledExecutorService scheduler;

    /** service -> 实例快照 */
    private volatile Map<String, List<ServiceInstance>> snapshot = Map.of();

    public DiscoveryManager(GatewayConfig.NacosConfig config) {
        this.config = config;
        this.client = new NacosDiscoveryClient(config);
        BeanContainer.registerBean(this);
    }

    /**
     * 启动轮询（未启用或无路由时自动跳过）
     */
    public void start() {
        if (!Boolean.TRUE.equals(config.getEnabled())) {
            log.info("服务发现未启用（nacos.enabled=false），实例信息完全由路由静态配置/Admin 提供");
            return;
        }

        long interval = config.getPollIntervalMs() != null && config.getPollIntervalMs() > 500
                ? config.getPollIntervalMs() : 5000L;

        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "nacos-discovery-poll");
            t.setDaemon(true);
            return t;
        });
        // 首次立即拉取，保证路由启动即有可用实例
        scheduler.scheduleWithFixedDelay(this::pollSafely, 0, interval, TimeUnit.MILLISECONDS);
        log.info("服务发现已启动: serverAddr={}, group={}, namespace={}, interval={}ms",
                config.getServerAddr(), config.getGroup(), config.getNamespace(), interval);
    }

    /**
     * 停止轮询并释放资源
     */
    public void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
            log.info("服务发现轮询已停止");
        }
    }

    /**
     * 当前快照（service -> 实例列表）
     */
    public Map<String, List<ServiceInstance>> getSnapshot() {
        return snapshot;
    }

    /**
     * 单次轮询（拉取服务列表 → 逐服务拉取实例 → 变更则通知 RouteManager）
     */
    private void pollSafely() {
        try {
            Map<String, List<ServiceInstance>> newSnapshot = fetchSnapshot();
            if (newSnapshot.isEmpty()) {
                log.debug("Nacos 无可用服务实例，跳过本轮更新");
                return;
            }
            if (snapshotEquals(newSnapshot, snapshot)) {
                return;
            }

            this.snapshot = newSnapshot;
            RouteManager routeManager = BeanContainer.getBean(RouteManager.class);
            if (routeManager != null) {
                routeManager.applyDiscoveredSnapshot(newSnapshot);
            }
            newSnapshot.forEach((service, instances) -> log.info(
                    "[Nacos] 服务 {} 实例已更新: {}", service,
                    instances.stream().map(i -> i.getHost() + ":" + i.getPort()).toList()));
        } catch (Exception e) {
            if (!Boolean.TRUE.equals(config.getKeepStaleSnapshot())) {
                this.snapshot = Map.of();
                RouteManager routeManager = BeanContainer.getBean(RouteManager.class);
                if (routeManager != null) {
                    routeManager.applyDiscoveredSnapshot(this.snapshot);
                }
            }
            log.warn("[Nacos] 实例拉取失败，{}: {}", Boolean.TRUE.equals(config.getKeepStaleSnapshot())
                    ? "沿用上次快照" : "清空快照", e.getMessage());
        }
    }

    /**
     * 拉取全量快照：服务全列表 + 配置的 serviceIds 强制包含项
     */
    private Map<String, List<ServiceInstance>> fetchSnapshot() {
        Map<String, List<ServiceInstance>> result = new ConcurrentHashMap<>();

        List<String> services = client.listServices(100);
        if (config.getServiceIds() != null) {
            for (String extra : config.getServiceIds()) {
                if (extra != null && !extra.isBlank() && !services.contains(extra)) {
                    services.add(extra);
                }
            }
        }

        for (String service : services) {
            try {
                result.put(service, client.listInstances(service));
            } catch (Exception e) {
                log.warn("[Nacos] 服务 {} 实例拉取失败: {}", service, e.getMessage());
            }
        }
        return result;
    }

    /**
     * 简单差分比较（服务列表 + ip:port+权重+健康状态）
     */
    private static boolean snapshotEquals(Map<String, List<ServiceInstance>> a, Map<String, List<ServiceInstance>> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (Map.Entry<String, List<ServiceInstance>> entry : a.entrySet()) {
            List<ServiceInstance> bl = b.get(entry.getKey());
            if (bl == null || bl.size() != entry.getValue().size()) {
                return false;
            }
            // 无序对比：每个实例按 instanceId 匹配后比较权重与健康状态
            Map<String, ServiceInstance> bMap = new ConcurrentHashMap<>();
            bl.forEach(i -> bMap.put(i.getInstanceId(), i));
            for (ServiceInstance ai : entry.getValue()) {
                ServiceInstance bi = bMap.get(ai.getInstanceId());
                if (bi == null || bi.getWeight() != ai.getWeight() || bi.isHealthy() != ai.isHealthy()) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * 快照摘要（调试/日志用）
     */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        snapshot.forEach((k, v) -> sb.append(k).append('=').append(v.size()).append(' '));
        String s = sb.toString().trim();
        return s.isEmpty() ? "(empty)" : s;
    }
}
