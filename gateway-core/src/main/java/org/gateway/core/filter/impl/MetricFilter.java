package org.gateway.core.filter.impl;

import org.gateway.common.enums.FilterPhase;
import org.gateway.common.enums.FilterType;
import org.gateway.common.model.GatewayRequest;
import org.gateway.common.model.GatewayResponse;
import org.gateway.core.bean.BeanContainer;
import org.gateway.core.filter.AbstractGatewayFilter;
import org.gateway.core.monitor.MetricCollector;

import lombok.extern.slf4j.Slf4j;

/**
 * 监控指标过滤器
 * 在 POST/ERROR 阶段记录每次请求的指标（路由、状态码、RT），写入 MetricCollector。
 *
 * <p>执行顺序：后置过滤器中最先执行（order=0），早于 LogFilter 的 postFilter。
 * <p>RT 来源：LogFilter.preFilter 设置的 inboundTime → 回退到 GatewayRequest.timestamp。
 * <p>异常处理：记录异常但不中断请求链路。
 */
@Slf4j
public class MetricFilter extends AbstractGatewayFilter {

    public MetricFilter() {
        super("metric-filter", FilterType.METRIC, FilterPhase.POST, 0);
    }

    @Override
    public GatewayResponse postFilter(GatewayRequest request, GatewayResponse response) {
        recordMetric(request, response.getStatus());
        return response;
    }

    @Override
    public GatewayResponse errorFilter(GatewayRequest request, Throwable ex) {
        // 从异常中提取状态码
        int status = 500;
        if (ex instanceof org.gateway.common.exception.GatewayBusinessException gex) {
            status = gex.getStatusCode();
        }
        recordMetric(request, status);
        return null;
    }

    /**
     * 记录指标到 MetricCollector
     */
    private void recordMetric(GatewayRequest request, int status) {
        try {
            MetricCollector collector = BeanContainer.getBean(MetricCollector.class);
            if (collector == null) {
                return;
            }

            String routeId = request.getAttribute("routeId");

            // RT：优先使用 LogFilter 设置的 inboundTime，回退到请求解码时间戳
            Long inboundTime = request.getAttribute("inboundTime");
            long rt;
            if (inboundTime != null) {
                rt = System.currentTimeMillis() - inboundTime;
            } else {
                rt = System.currentTimeMillis() - request.getTimestamp();
            }

            collector.record(routeId, status, rt);
        } catch (Exception e) {
            log.warn("指标记录异常: {}", e.getMessage());
        }
    }
}
