package org.gateway.admin.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 网关路由实体
 */
@Data
@TableName("gateway_route")
public class GatewayRoute {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 路由唯一标识 */
    private String routeId;

    /** 匹配路径 */
    private String path;

    /** 是否启用 */
    private Boolean enabled;

    /** 匹配优先级 */
    private Integer sortOrder;

    /** 限流阈值(每秒) */
    private Integer limitRate;

    /** 认证路径(JSON数组) */
    private String authPaths;

    /** 熔断阈值(百分比) */
    private Integer circuitBreakerLimit;

    /** 服务发现绑定的注册中心服务名，非空时实例由 Nacos 提供（静态实例作为兜底） */
    private String discoveryServiceId;

    /** 认证模式：PASS_THROUGH=透传JWT（默认）；INLINE=网关解析并注入用户信息头 */
    private String authMode;

    /** 描述 */
    private String description;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
