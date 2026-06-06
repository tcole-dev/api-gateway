package org.gateway.core.monitor;

import java.util.Set;
import java.util.concurrent.*;

import com.alibaba.fastjson2.JSON;
import org.gateway.common.model.MetricData;
import org.gateway.core.bean.BeanContainer;
import org.gateway.core.bean.Component;
import org.gateway.core.client.RedissonComponent;
import org.redisson.api.RMap;
import org.redisson.client.codec.StringCodec;
import lombok.extern.slf4j.Slf4j;

/**
 * 监控指标采集器
 * - 滑动窗口(60s) + 滑动直方图(15桶) + 精确最大值
 * - 按路由维度分组统计
 * - 定时清理过期路由、定时打印指标日志、定时推送到 Redis
 */
@Slf4j
public class MetricCollector implements Component {

    private static final String METRIC_GLOBAL_KEY = "METRIC:GLOBAL";
    private static final String METRIC_ROUTE_PREFIX = "METRIC:ROUTE:";

    // 全局统计
    private final RouteStats global = new RouteStats();
    // 路由维度统计
    private final ConcurrentHashMap<String, RouteStats> routes = new ConcurrentHashMap<>();
    private static final long CLEANUP_MS = 5 * 60 * 1000;   // 清理间隔：5分钟
    private static final long EXPIRE_MS = 30 * 60 * 1000;   // 过期时间：30分钟
    private static final long LOG_INTERVAL_MS = 60 * 1000;   // 日志打印间隔：1分钟
    private static final long PUSH_INTERVAL_MS = 60 * 1000;   // Redis推送间隔：10秒
    private final ScheduledExecutorService scheduler;

    public MetricCollector() {
        scheduler = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "metric-scheduler");
            t.setDaemon(true);
            return t;
        });
        // 定时清理过期路由
        scheduler.scheduleAtFixedRate(this::cleanup, CLEANUP_MS, CLEANUP_MS, TimeUnit.MILLISECONDS);
        // 定时打印指标日志
        scheduler.scheduleAtFixedRate(this::logMetrics, LOG_INTERVAL_MS, LOG_INTERVAL_MS, TimeUnit.MILLISECONDS);
        // 定时推送到 Redis（供 Admin 读取）
        scheduler.scheduleAtFixedRate(this::pushToRedis, PUSH_INTERVAL_MS, PUSH_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    /**
     * 记录请求（写入全局+对应路由）
     */
    public void record(String routeId, int status, long rt) {
        global.record(status, rt);
        if (routeId != null && !routeId.isEmpty()) {
            routes.computeIfAbsent(routeId, k -> new RouteStats()).record(status, rt);
        }
    }

    /**
     * 全局快照（不重置）
     */
    public MetricData snapshot() {
        return snapshot(null);
    }

    /**
     * 指定路由快照（不重置）
     */
    public MetricData snapshot(String routeId) {
        RouteStats rs = (routeId == null) ? global : routes.get(routeId);
        if (rs == null) return empty(routeId);
        rs.lock.readLock().lock();
        try {
            return rs.buildSnapshot(false, routeId);
        } finally {
            rs.lock.readLock().unlock();
        }
    }

    /**
     * 全局快照（重置）
     */
    public MetricData snapshotAndReset() { return snapshotAndReset(null); }

    /**
     * 指定路由快照（重置）
     */
    public MetricData snapshotAndReset(String routeId) {
        RouteStats rs = (routeId == null) ? global : routes.get(routeId);
        if (rs == null) return empty(routeId);
        rs.lock.writeLock().lock();
        try { return rs.buildSnapshot(true, routeId); }
        finally { rs.lock.writeLock().unlock(); }
    }

    /**
     * 移除路由统计
     */
    public void removeRoute(String routeId) { routes.remove(routeId); }

    /**
     * 获取跟踪的路由ID集合
     */
    public Set<String> getTrackedRoutes() { return routes.keySet(); }

    /**
     * 清空所有指标
     */
    public void clear() {
        global.clear();
        routes.values().forEach(RouteStats::clear);
    }

    /**
     * 关闭定时任务
     */
    public void shutdown() { scheduler.shutdown(); }

    // ======================== 内部方法 ========================

    /**
     * 推送指标到 Redis（供 Admin 读取）
     */
    private void pushToRedis() {
        try {
            RedissonComponent rc = BeanContainer.getBean(RedissonComponent.class);
            if (rc == null || rc.getClient() == null) return;

            // 全局指标
            MetricData globalData = snapshot();
            RMap<String, String> globalMap = rc.getClient().getMap(METRIC_GLOBAL_KEY, StringCodec.INSTANCE);
            globalMap.put("data", JSON.toJSONString(globalData));

            // 各路由指标
            for (String routeId : getTrackedRoutes()) {
                MetricData routeData = snapshot(routeId);
                RMap<String, String> routeMap = rc.getClient().getMap(METRIC_ROUTE_PREFIX + routeId, StringCodec.INSTANCE);
                routeMap.put("data", JSON.toJSONString(routeData));
            }
            log.info("指标信息已更新到 Redis");
        } catch (Exception e) {
            log.warn("指标推送到Redis异常: {}", e.getMessage());
        }
    }

    /**
     * 清理过期路由
     */
    private void cleanup() {
        long now = System.currentTimeMillis();
        int[] removed = {0};
        routes.entrySet().removeIf(entry -> {
            RouteStats rs = entry.getValue();
            if (now - rs.lastActiveMs.get() > EXPIRE_MS) {
                rs.lock.writeLock().lock();
                try {
                    if (now - rs.lastActiveMs.get() > EXPIRE_MS) {
                        removed[0]++;
                        return true;
                    }
                } finally { rs.lock.writeLock().unlock(); }
            }
            return false;
        });
        if (removed[0] > 0) log.info("清理过期路由统计: {} 个", removed[0]);
    }

    /**
     * 定时打印指标日志
     */
    private void logMetrics() {
        try {
            // 全局指标
            MetricData globalData = snapshot();
            log.info("[METRIC] 全局: qps={}, p50={}ms, p99={}ms, errors={}, errRate={}%",
                    globalData.getAvgQps(), globalData.getP50(), globalData.getP99(),
                    globalData.getErrorCount(), String.format("%.1f", globalData.getErrorRate()));

            // 各路由指标
            for (String routeId : getTrackedRoutes()) {
                MetricData routeData = snapshot(routeId);
                log.info("[METRIC] {}: qps={}, p50={}ms, p99={}ms, errors={}, errRate={}%",
                        routeId, routeData.getAvgQps(), routeData.getP50(), routeData.getP99(),
                        routeData.getErrorCount(), String.format("%.1f", routeData.getErrorRate()));
            }
        } catch (Exception e) {
            log.warn("指标日志打印异常: {}", e.getMessage());
        }
    }

    /**
     * 创建空快照
     */
    private static MetricData empty(String routeId) {
        MetricData d = new MetricData();
        d.setRouteId(routeId);
        d.setTimestamp(System.currentTimeMillis());
        return d;
    }
}
