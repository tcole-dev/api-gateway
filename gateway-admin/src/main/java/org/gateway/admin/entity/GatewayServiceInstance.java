package org.gateway.admin.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 网关服务实例实体
 */
@Data
@TableName("gateway_service_instance")
public class GatewayServiceInstance {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属路由ID */
    private String routeId;

    /** 实例唯一标识 */
    private String instanceId;

    /** 主机地址 */
    private String host;

    /** 端口号 */
    private Integer port;

    /** 权重 */
    private Integer weight;

    /** 健康状态 */
    private Boolean healthy;

    /** 协议 */
    private String scheme;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
