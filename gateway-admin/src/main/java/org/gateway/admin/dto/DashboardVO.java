package org.gateway.admin.dto;

import lombok.Data;

/**
 * 仪表盘概览数据
 */
@Data
public class DashboardVO {

    /** 路由总数 */
    private long routeCount;

    /** 实例总数 */
    private long instanceCount;

    /** 启用的路由数 */
    private long enabledRouteCount;

    /** 健康实例数 */
    private long healthyInstanceCount;
}
