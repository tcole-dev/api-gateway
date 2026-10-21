package org.gateway.admin.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 路由创建/更新DTO
 */
@Data
public class RouteDTO {

    @NotBlank(message = "路由ID不能为空")
    private String routeId;

    @NotBlank(message = "路径不能为空")
    private String path;

    @NotNull(message = "启用状态不能为空")
    private Boolean enabled = true;

    private Integer sortOrder = 0;

    private Integer limitRate = 0;

    /** 认证路径列表，null不认证，["*"]全认证 */
    private List<String> authPaths;

    /** 认证模式：PASS_THROUGH（默认，透传JWT）/ INLINE（网关解析注入用户信息头） */
    private String authMode;

    /** 服务发现绑定的注册中心服务名，非空时实例由 Nacos 提供（静态实例作为兜底） */
    private String discoveryServiceId;

    private Integer circuitBreakerLimit = 50;

    private String description;
}
