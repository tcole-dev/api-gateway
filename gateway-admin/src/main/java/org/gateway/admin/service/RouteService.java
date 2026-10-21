package org.gateway.admin.service;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import org.gateway.admin.common.BusinessException;
import org.gateway.admin.common.PageResult;
import org.gateway.admin.dto.InstanceVO;
import org.gateway.admin.dto.RouteDTO;
import org.gateway.admin.dto.RouteVO;
import org.gateway.admin.entity.GatewayRoute;
import org.gateway.admin.entity.GatewayServiceInstance;
import org.gateway.admin.mapper.GatewayRouteMapper;
import org.gateway.admin.mapper.GatewayServiceInstanceMapper;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 路由管理服务
 */
@Service
@RequiredArgsConstructor
public class RouteService {

    private final GatewayRouteMapper routeMapper;
    private final GatewayServiceInstanceMapper instanceMapper;

    /**
     * 分页查询路由
     */
    public PageResult<RouteVO> pageQuery(int pageNum, int pageSize, String routeId, Boolean enabled) {
        LambdaQueryWrapper<GatewayRoute> wrapper = new LambdaQueryWrapper<>();
        if (routeId != null && !routeId.isBlank()) {
            wrapper.like(GatewayRoute::getRouteId, routeId);
        }
        if (enabled != null) {
            wrapper.eq(GatewayRoute::getEnabled, enabled);
        }
        wrapper.orderByDesc(GatewayRoute::getSortOrder);

        Page<GatewayRoute> page = routeMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);

        List<RouteVO> records = page.getRecords().stream()
                .map(this::toVO)
                .collect(Collectors.toList());

        return new PageResult<>(records, page.getTotal(), pageNum, pageSize);
    }

    /**
     * 查询路由详情
     */
    public RouteVO getById(Long id) {
        GatewayRoute route = routeMapper.selectById(id);
        if (route == null) {
            throw new BusinessException(404, "路由不存在");
        }
        return toVO(route);
    }

    /**
     * 创建路由
     */
    @Transactional
    public RouteVO create(RouteDTO dto) {
        Long count = routeMapper.selectCount(
                new LambdaQueryWrapper<GatewayRoute>().eq(GatewayRoute::getRouteId, dto.getRouteId())
        );
        if (count > 0) {
            throw new BusinessException("路由ID已存在: " + dto.getRouteId());
        }

        GatewayRoute route = toEntity(dto);
        routeMapper.insert(route);
        return toVO(route);
    }

    /**
     * 更新路由
     */
    @Transactional
    public RouteVO update(Long id, RouteDTO dto) {
        GatewayRoute route = routeMapper.selectById(id);
        if (route == null) {
            throw new BusinessException(404, "路由不存在");
        }

        if (!route.getRouteId().equals(dto.getRouteId())) {
            Long count = routeMapper.selectCount(
                    new LambdaQueryWrapper<GatewayRoute>()
                            .eq(GatewayRoute::getRouteId, dto.getRouteId())
                            .ne(GatewayRoute::getId, id)
            );
            if (count > 0) {
                throw new BusinessException("路由ID已存在: " + dto.getRouteId());
            }
        }

        route.setRouteId(dto.getRouteId());
        route.setPath(dto.getPath());
        route.setEnabled(dto.getEnabled());
        route.setSortOrder(dto.getSortOrder());
        route.setLimitRate(dto.getLimitRate());
        route.setCircuitBreakerLimit(dto.getCircuitBreakerLimit());
        route.setDescription(dto.getDescription());
        route.setAuthPaths(dto.getAuthPaths() != null ? JSON.toJSONString(dto.getAuthPaths()) : null);
        route.setAuthMode(dto.getAuthMode() == null || dto.getAuthMode().isBlank() ? "PASS_THROUGH" : dto.getAuthMode());
        route.setDiscoveryServiceId(dto.getDiscoveryServiceId());

        routeMapper.updateById(route);
        return toVO(route);
    }

    /**
     * 删除路由（同时删除关联实例）
     */
    @Transactional
    public void delete(Long id) {
        GatewayRoute route = routeMapper.selectById(id);
        if (route == null) {
            throw new BusinessException(404, "路由不存在");
        }

        instanceMapper.delete(
                new LambdaQueryWrapper<GatewayServiceInstance>()
                        .eq(GatewayServiceInstance::getRouteId, route.getRouteId())
        );
        routeMapper.deleteById(id);
    }

    /**
     * 切换启用状态
     */
    public void toggleEnabled(Long id, boolean enabled) {
        GatewayRoute route = routeMapper.selectById(id);
        if (route == null) {
            throw new BusinessException(404, "路由不存在");
        }
        route.setEnabled(enabled);
        routeMapper.updateById(route);
    }

    /**
     * 查询所有启用的路由
     */
    public List<GatewayRoute> listEnabled() {
        return routeMapper.selectList(
                new LambdaQueryWrapper<GatewayRoute>().eq(GatewayRoute::getEnabled, true)
        );
    }

    // ==================== 转换方法 ====================

    private GatewayRoute toEntity(RouteDTO dto) {
        GatewayRoute route = new GatewayRoute();
        route.setRouteId(dto.getRouteId());
        route.setPath(dto.getPath());
        route.setEnabled(dto.getEnabled());
        route.setSortOrder(dto.getSortOrder());
        route.setLimitRate(dto.getLimitRate());
        route.setCircuitBreakerLimit(dto.getCircuitBreakerLimit());
        route.setDescription(dto.getDescription());
        route.setAuthPaths(dto.getAuthPaths() != null ? JSON.toJSONString(dto.getAuthPaths()) : null);
        route.setAuthMode(dto.getAuthMode() == null || dto.getAuthMode().isBlank() ? "PASS_THROUGH" : dto.getAuthMode());
        route.setDiscoveryServiceId(dto.getDiscoveryServiceId());
        return route;
    }

    private RouteVO toVO(GatewayRoute route) {
        RouteVO vo = new RouteVO();
        BeanUtils.copyProperties(route, vo);

        List<GatewayServiceInstance> instances = instanceMapper.selectList(
                new LambdaQueryWrapper<GatewayServiceInstance>()
                        .eq(GatewayServiceInstance::getRouteId, route.getRouteId())
        );
        vo.setInstances(instances.stream().map(this::toInstanceVO).collect(Collectors.toList()));

        if (route.getAuthPaths() != null && !route.getAuthPaths().isBlank()) {
            vo.setAuthPaths(JSON.parseArray(route.getAuthPaths(), String.class));
        }

        return vo;
    }

    private InstanceVO toInstanceVO(GatewayServiceInstance inst) {
        InstanceVO vo = new InstanceVO();
        BeanUtils.copyProperties(inst, vo);
        return vo;
    }
}
