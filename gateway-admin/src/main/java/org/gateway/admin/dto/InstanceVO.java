package org.gateway.admin.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 实例视图对象
 */
@Data
public class InstanceVO {

    private Long id;
    private String routeId;
    private String instanceId;
    private String host;
    private Integer port;
    private Integer weight;
    private Boolean healthy;
    private String scheme;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
