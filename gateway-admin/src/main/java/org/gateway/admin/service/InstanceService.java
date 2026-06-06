package org.gateway.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.gateway.admin.common.BusinessException;
import org.gateway.admin.dto.InstanceDTO;
import org.gateway.admin.dto.InstanceVO;
import org.gateway.admin.entity.GatewayServiceInstance;
import org.gateway.admin.mapper.GatewayServiceInstanceMapper;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 服务实例管理服务
 */
@Service
@RequiredArgsConstructor
public class InstanceService {

    private final GatewayServiceInstanceMapper instanceMapper;

    /**
     * 查询路由下的实例列表
     */
    public List<InstanceVO> listByRouteId(String routeId) {
        List<GatewayServiceInstance> list = instanceMapper.selectList(
                new LambdaQueryWrapper<GatewayServiceInstance>()
                        .eq(GatewayServiceInstance::getRouteId, routeId)
        );
        return list.stream().map(this::toVO).collect(Collectors.toList());
    }

    /**
     * 创建实例
     */
    public InstanceVO create(InstanceDTO dto) {
        // 检查 instanceId 唯一性
        Long count = instanceMapper.selectCount(
                new LambdaQueryWrapper<GatewayServiceInstance>()
                        .eq(GatewayServiceInstance::getInstanceId, dto.getInstanceId())
        );
        if (count > 0) {
            throw new BusinessException("实例ID已存在: " + dto.getInstanceId());
        }

        GatewayServiceInstance inst = new GatewayServiceInstance();
        BeanUtils.copyProperties(dto, inst);
        instanceMapper.insert(inst);

        return toVO(inst);
    }

    /**
     * 更新实例
     */
    public InstanceVO update(Long id, InstanceDTO dto) {
        GatewayServiceInstance inst = instanceMapper.selectById(id);
        if (inst == null) {
            throw new BusinessException(404, "实例不存在");
        }

        // 如果修改了 instanceId，检查唯一性
        if (!inst.getInstanceId().equals(dto.getInstanceId())) {
            Long count = instanceMapper.selectCount(
                    new LambdaQueryWrapper<GatewayServiceInstance>()
                            .eq(GatewayServiceInstance::getInstanceId, dto.getInstanceId())
                            .ne(GatewayServiceInstance::getId, id)
            );
            if (count > 0) {
                throw new BusinessException("实例ID已存在: " + dto.getInstanceId());
            }
        }

        BeanUtils.copyProperties(dto, inst);
        instanceMapper.updateById(inst);

        return toVO(inst);
    }

    /**
     * 删除实例
     */
    public void delete(Long id) {
        GatewayServiceInstance inst = instanceMapper.selectById(id);
        if (inst == null) {
            throw new BusinessException(404, "实例不存在");
        }
        instanceMapper.deleteById(id);
    }

    /**
     * 切换健康状态
     */
    public void toggleHealth(Long id, boolean healthy) {
        GatewayServiceInstance inst = instanceMapper.selectById(id);
        if (inst == null) {
            throw new BusinessException(404, "实例不存在");
        }
        inst.setHealthy(healthy);
        instanceMapper.updateById(inst);
    }

    /**
     * 查询所有实例（用于统计）
     */
    public List<GatewayServiceInstance> listAll() {
        return instanceMapper.selectList(null);
    }

    private InstanceVO toVO(GatewayServiceInstance inst) {
        InstanceVO vo = new InstanceVO();
        BeanUtils.copyProperties(inst, vo);
        return vo;
    }
}
