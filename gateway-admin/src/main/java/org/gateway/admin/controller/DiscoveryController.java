package org.gateway.admin.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.gateway.admin.common.Result;
import org.gateway.admin.dto.DiscoveryInstanceVO;
import org.gateway.admin.dto.DiscoveryServiceVO;
import org.gateway.admin.service.NacosClientService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

/**
 * 服务发现接口
 * 感知 Nacos 注册实例信息：服务列表（含实例）/ 单服务实例 / 元信息
 */
@RestController
@RequestMapping("/api/admin/discovery")
@RequiredArgsConstructor
public class DiscoveryController {

    private final NacosClientService nacosClientService;

    /**
     * 服务列表（含各服务的实例明细）
     */
    @GetMapping("/services")
    public Result<List<DiscoveryServiceVO>> services() {
        return Result.ok(DiscoveryServiceVO.from(nacosClientService.listServicesWithInstances()));
    }

    /**
     * 指定服务的实例列表
     */
    @GetMapping("/instances")
    public Result<List<DiscoveryInstanceVO>> instancesOf(@RequestParam String service) {
        return Result.ok(DiscoveryInstanceVO.from(nacosClientService.listInstances(service)));
    }

    /**
     * Nacos 元信息（地址/分组，用于前端展示）
     */
    @GetMapping("/info")
    public Result<Map<String, String>> info() {
        Map<String, String> info = new LinkedHashMap<>();
        info.put("serverAddr", nacosClientService.getServerAddr());
        info.put("group", nacosClientService.getGroup());
        info.put("namespace", nacosClientService.getNamespace());
        return Result.ok(info);
    }
}
