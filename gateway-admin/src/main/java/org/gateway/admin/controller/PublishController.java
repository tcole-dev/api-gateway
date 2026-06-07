package org.gateway.admin.controller;

import lombok.RequiredArgsConstructor;
import org.gateway.admin.common.Result;
import org.gateway.admin.dto.PublishStatusVO;
import org.gateway.admin.service.RedisSyncService;
import org.springframework.web.bind.annotation.*;

/**
 * 发布管理控制器
 */
@RestController
@RequestMapping("/api/admin/routes")
@RequiredArgsConstructor
public class PublishController {

    private final RedisSyncService redisSyncService;

    /**
     * 发布路由到网关
     * 将数据库中的路由配置同步到 Redis，触发网关核心热更新
     */
    @PostMapping("/publish")
    public Result<String> publish() {
        int count = redisSyncService.syncRoutes();
        return Result.ok("发布成功，共同步 " + count + " 条路由", null);
    }

    /**
     * 查询发布状态
     */
    @GetMapping("/publish/status")
    public Result<PublishStatusVO> publishStatus() {
        PublishStatusVO vo = new PublishStatusVO();
        vo.setPublishedCount(redisSyncService.getPublishedCount());
        vo.setRedisConnected(redisSyncService.isRedisConnected());
        // 最后发布时间可以从 Redis 或数据库记录中获取
        vo.setLastPublishTime("—");
        return Result.ok(vo);
    }
}
