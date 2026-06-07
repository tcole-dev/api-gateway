package org.gateway.admin.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.gateway.admin.common.PageResult;
import org.gateway.admin.common.Result;
import org.gateway.admin.dto.RouteDTO;
import org.gateway.admin.dto.RouteVO;
import org.gateway.admin.service.RouteService;
import org.springframework.web.bind.annotation.*;

/**
 * 路由管理控制器
 */
@RestController
@RequestMapping("/api/admin/routes")
@RequiredArgsConstructor
public class RouteController {

    private final RouteService routeService;

    /**
     * 分页查询路由
     */
    @GetMapping
    public Result<PageResult<RouteVO>> page(
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam(required = false) String routeId,
            @RequestParam(required = false) Boolean enabled
    ) {
        return Result.ok(routeService.pageQuery(pageNum, pageSize, routeId, enabled));
    }

    /**
     * 查询路由详情
     */
    @GetMapping("/{id}")
    public Result<RouteVO> detail(@PathVariable Long id) {
        return Result.ok(routeService.getById(id));
    }

    /**
     * 创建路由
     */
    @PostMapping
    public Result<RouteVO> create(@Valid @RequestBody RouteDTO dto) {
        return Result.ok("创建成功", routeService.create(dto));
    }

    /**
     * 更新路由
     */
    @PutMapping("/{id}")
    public Result<RouteVO> update(@PathVariable Long id, @Valid @RequestBody RouteDTO dto) {
        return Result.ok("更新成功", routeService.update(id, dto));
    }

    /**
     * 删除路由
     */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        routeService.delete(id);
        return Result.ok("删除成功", null);
    }

    /**
     * 启用/禁用路由
     */
    @PatchMapping("/{id}/toggle")
    public Result<Void> toggle(@PathVariable Long id, @RequestParam boolean enabled) {
        routeService.toggleEnabled(id, enabled);
        return Result.ok(enabled ? "已启用" : "已禁用", null);
    }
}
