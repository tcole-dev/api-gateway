package org.gateway.admin.controller;

import lombok.RequiredArgsConstructor;
import org.gateway.admin.common.Result;
import org.gateway.admin.dto.DashboardVO;
import org.gateway.admin.dto.MetricVO;
import org.gateway.admin.service.DashboardService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仪表盘控制器
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardService dashboardService;

    /**
     * 全局概览数据
     */
    @GetMapping("/dashboard/overview")
    public Result<DashboardVO> overview() {
        return Result.ok(dashboardService.getOverview());
    }

    /**
     * 监控指标
     */
    @GetMapping("/metrics")
    public Result<MetricVO> metrics() {
        return Result.ok(dashboardService.getMetrics());
    }
}
