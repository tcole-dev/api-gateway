package org.gateway.admin.dto;

import java.util.List;

import org.gateway.admin.service.NacosClientService;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 服务发现实例视图
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DiscoveryInstanceVO {

    /** 实例ID */
    private String instanceId;

    /** 主机 */
    private String host;

    /** 端口 */
    private int port;

    /** 权重 */
    private double weight;

    /** 健康状态 */
    private boolean healthy;

    public static List<DiscoveryInstanceVO> from(List<NacosClientService.InstanceInfo> instances) {
        return instances.stream()
                .map(i -> new DiscoveryInstanceVO(i.instanceId(), i.host(), i.port(), i.weight(), i.healthy()))
                .toList();
    }
}
