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

    /** 描述 */
    private String description;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
