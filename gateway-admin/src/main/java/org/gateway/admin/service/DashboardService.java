package org.gateway.admin.service;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.gateway.admin.dto.DashboardVO;
import org.gateway.admin.dto.MetricVO;
import org.gateway.admin.entity.GatewayRoute;
import org.gateway.admin.entity.GatewayServiceInstance;
import org.gateway.admin.mapper.GatewayRouteMapper;
import org.gateway.admin.mapper.GatewayServiceInstanceMapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 仪表盘服务
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DashboardService {

    private static final String METRIC_GLOBAL_KEY = "METRIC:GLOBAL";
    private static final String METRIC_ROUTE_PREFIX = "METRIC:ROUTE:";

    private final GatewayRouteMapper routeMapper;
    private final GatewayServiceInstanceMapper instanceMapper;
    private final StringRedisTemplate redisTemplate;
    private final NacosClientService nacosClientService;

    /**
     * 获取概览数据
     */
    public DashboardVO getOverview() {
        DashboardVO vo = new DashboardVO();

        vo.setRouteCount(routeMapper.selectCount(null));
        vo.setEnabledRouteCount(routeMapper.selectCount(
                new LambdaQueryWrapper<GatewayRoute>().eq(GatewayRoute::getEnabled, true)
        ));

        List<GatewayServiceInstance> instances = instanceMapper.selectList(null);
        long staticCount = instances.size();
        long staticHealthy = instances.stream().filter(GatewayServiceInstance::getHealthy).count();

        // 绑定 Nacos 的路由没有静态实例，其实例来自注册中心：按绑定服务去重后统计
        long discoveredCount = 0;
        long discoveredHealthy = 0;
        try {
            Set<String> discoveredServices = new HashSet<>();
            for (GatewayRoute route : routeMapper.selectList(null)) {
                String svc = route.getDiscoveryServiceId();
                if (svc != null && !svc.isBlank()) {
                    discoveredServices.add(svc);
                }
            }
            if (!discoveredServices.isEmpty()) {
                Map<String, List<NacosClientService.InstanceInfo>> all = nacosClientService.listServicesWithInstances();
                for (String svc : discoveredServices) {
                    List<NacosClientService.InstanceInfo> list = all.get(svc);
                    if (list == null) {
                        continue;
                    }
                    discoveredCount += list.size();
                    discoveredHealthy += list.stream().filter(NacosClientService.InstanceInfo::healthy).count();
                }
            }
        } catch (Exception e) {
            log.warn("统计注册中心实例失败: {}", e.getMessage());
        }

        vo.setInstanceCount(staticCount + discoveredCount);
        vo.setHealthyInstanceCount(staticHealthy + discoveredHealthy);

        return vo;
    }

    /**
     * 获取监控指标（从 Redis 读取 core 推送的数据）
     * 无数据时返回零值对象，前端无需判空
     */
    public MetricVO getMetrics() {
        MetricVO vo = new MetricVO();

        // 读取全局指标（Core 以 Hash 存储，field="data"）
        try {
            Object globalJson = redisTemplate.opsForHash().get(METRIC_GLOBAL_KEY, "data");
            if (globalJson != null) {
                vo.setGlobal(JSON.parseObject(globalJson.toString(), MetricVO.MetricItem.class));
            }
        } catch (Exception e) {
            log.warn("读取全局指标失败: {}", e.getMessage());
        }

        // 全局指标为空时返回零值
        if (vo.getGlobal() == null) {
            vo.setGlobal(emptyMetric(null));
        }

        // 读取各路由指标（Core 以 Hash 存储，field="data"）
        List<MetricVO.MetricItem> routeMetrics = new ArrayList<>();
        try {
            Set<String> keys = redisTemplate.keys(METRIC_ROUTE_PREFIX + "*");
            if (keys != null) {
                for (String key : keys) {
                    Object json = redisTemplate.opsForHash().get(key, "data");
                    if (json != null) {
                        routeMetrics.add(JSON.parseObject(json.toString(), MetricVO.MetricItem.class));
                    }
                }
            }
        } catch (Exception e) {
            log.warn("读取路由指标失败: {}", e.getMessage());
        }
        vo.setRoutes(routeMetrics);

        return vo;
    }

    private MetricVO.MetricItem emptyMetric(String routeId) {
        MetricVO.MetricItem item = new MetricVO.MetricItem();
        item.setRouteId(routeId);
        item.setTimestamp(System.currentTimeMillis());
        return item;
    }
}
