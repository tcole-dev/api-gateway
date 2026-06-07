package org.gateway.admin.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 实例创建/更新DTO
 */
@Data
public class InstanceDTO {

    private String routeId;

    @NotBlank(message = "实例ID不能为空")
    private String instanceId;

    @NotBlank(message = "主机地址不能为空")
    private String host;

    @NotNull(message = "端口号不能为空")
    @Min(value = 1, message = "端口号必须大于0")
    private Integer port;

    private Integer weight = 100;

    private Boolean healthy = true;

    private String scheme = "http";
}
