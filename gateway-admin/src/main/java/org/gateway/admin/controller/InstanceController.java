package org.gateway.admin.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.gateway.admin.common.Result;
import org.gateway.admin.dto.InstanceDTO;
import org.gateway.admin.dto.InstanceVO;
import org.gateway.admin.service.InstanceService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 服务实例管理控制器
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class InstanceController {

    private final InstanceService instanceService;

    /**
     * 查询路由下的实例列表
     */
    @GetMapping("/routes/{routeId}/instances")
    public Result<List<InstanceVO>> listByRoute(@PathVariable String routeId) {
        return Result.ok(instanceService.listByRouteId(routeId));
    }

    /**
     * 创建实例
     */
    @PostMapping("/instances")
    public Result<InstanceVO> create(@Valid @RequestBody InstanceDTO dto) {
        return Result.ok("创建成功", instanceService.create(dto));
    }

    /**
     * 更新实例
     */
    @PutMapping("/instances/{id}")
    public Result<InstanceVO> update(@PathVariable Long id, @Valid @RequestBody InstanceDTO dto) {
        return Result.ok("更新成功", instanceService.update(id, dto));
    }

    /**
     * 删除实例
     */
    @DeleteMapping("/instances/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        instanceService.delete(id);
        return Result.ok("删除成功", null);
    }

    /**
     * 切换健康状态
     */
    @PatchMapping("/instances/{id}/health")
    public Result<Void> toggleHealth(@PathVariable Long id, @RequestParam boolean healthy) {
        instanceService.toggleHealth(id, healthy);
        return Result.ok(healthy ? "已标记为健康" : "已标记为不健康", null);
    }
}
