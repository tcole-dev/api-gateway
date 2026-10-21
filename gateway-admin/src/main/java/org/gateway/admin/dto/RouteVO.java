package org.gateway.admin.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 路由视图对象（含实例列表）
 */
@Data
public class RouteVO {

    private Long id;
    private String routeId;
    private String path;
    private Boolean enabled;
    private Integer sortOrder;
    private Integer limitRate;
    private List<String> authPaths;
    private Integer circuitBreakerLimit;
    /** 认证模式：PASS_THROUGH / INLINE */
    private String authMode;
    /** 服务发现绑定的注册中心服务名，非空时实例由 Nacos 提供 */
    private String discoveryServiceId;
    private String description;
    private List<InstanceVO> instances;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
