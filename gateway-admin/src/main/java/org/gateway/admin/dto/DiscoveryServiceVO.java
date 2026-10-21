package org.gateway.admin.dto;

import java.util.List;
import java.util.Map;

import org.gateway.admin.service.NacosClientService;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 服务发现视图：注册中心上的服务及其实例明细
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DiscoveryServiceVO {

    /** 服务名 */
    private String service;

    /** 实例总数 */
    private int totalCount;

    /** 健康实例数 */
    private int healthyCount;

    /** 实例明细 */
    private List<DiscoveryInstanceVO> instances;

    public static List<DiscoveryServiceVO> from(Map<String, List<NacosClientService.InstanceInfo>> services) {
        return services.entrySet().stream().map(e -> {
            List<DiscoveryInstanceVO> instances = DiscoveryInstanceVO.from(e.getValue());
            int healthy = (int) instances.stream().filter(DiscoveryInstanceVO::isHealthy).count();
            return new DiscoveryServiceVO(e.getKey(), instances.size(), healthy, instances);
        }).toList();
    }
}
