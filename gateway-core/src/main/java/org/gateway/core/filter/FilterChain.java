package org.gateway.core.filter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.gateway.common.exception.GatewayBusinessException;
import org.gateway.common.exception.RouteCircuitException;
import org.gateway.common.exception.RouteNotFoundException;
import org.gateway.common.model.GatewayRequest;
import org.gateway.common.model.GatewayResponse;
import org.gateway.common.model.RouteDefinition;
import org.gateway.core.bean.Component;
import org.gateway.core.circuit.CircuitBreakerManager;
import org.gateway.core.filter.impl.LogFilter;
import org.gateway.core.filter.impl.MetricFilter;
import org.gateway.core.filter.impl.RateLimitFilter;
import org.gateway.core.proxy.ProxyService;
import org.gateway.core.router.RouteManager;

import lombok.extern.slf4j.Slf4j;

/**
 * 过滤器链
 * 职责：过滤器编排（前置 → 代理转发 → 后置），异常时执行异常过滤器
 */
@Slf4j
public class FilterChain implements Component {

    /** 前置过滤器（按 order 排序） */
    private final List<AbstractGatewayFilter> preFilters = new ArrayList<>();

    /** 后置过滤器（按 order 排序） */
    private final List<AbstractGatewayFilter> postFilters = new ArrayList<>();

    /** 异常过滤器（按 order 排序） */
    private final List<AbstractGatewayFilter> errorFilters = new ArrayList<>();

    /** 日志过滤器（构造时自动创建，最先/最后执行） */
    private final LogFilter logFilter;

    /** 监控过滤器（构造时自动创建，POST/ERROR 阶段执行） */
    private final MetricFilter metricFilter;

    /** 路由管理器 */
    private final RouteManager routeManager;

    /** 代理转发服务 */
    private final ProxyService proxyService;

    /** 熔断器管理器 */
    private final CircuitBreakerManager circuitBreakerManager;

    public FilterChain(RouteManager routeManager, ProxyService proxyService, CircuitBreakerManager circuitBreakerManager) {
        this.routeManager = routeManager;
        this.proxyService = proxyService;
        this.circuitBreakerManager = circuitBreakerManager;
        this.logFilter = new LogFilter();
        this.metricFilter = new MetricFilter();
    }

    /**
     * 执行过滤器链
     *
     * @param request 请求
     * @return 异步响应
     */
    public CompletableFuture<GatewayResponse> execute(GatewayRequest request) {
        try {
            // 1. 路由匹配（提前到过滤器之前，供限流等过滤器使用）
            RouteDefinition route = routeManager.matchRoute(request.getPath());
            if (route == null) {
                return failedWith(request, new RouteNotFoundException(request.getPath()));
            }
            request.setAttribute("route", route);
            request.setAttribute("routeId", route.getRouteId());
            request.setAttribute("limit", route.getLimit());

            // 2. 熔断器检查
            if (!circuitBreakerManager.allowRequest(route.getRouteId())) {
                return failedWith(request, new RouteCircuitException(route.getRouteId()));
            }
            // 记录熔断状态到 request 上下文，供后续过滤器使用
            var cb = circuitBreakerManager.getCircuitBreaker(route.getRouteId());
            request.setAttribute("circuitStatus", cb != null ? cb.getState() : null);

            // 3. 前置过滤器（同步快速路径：限流、鉴权等无IO操作）
            GatewayResponse preResult = executePreFilters(request);
            if (preResult != null) {
                return CompletableFuture.completedFuture(preResult);
            }
        } catch (Exception e) {
            // pre-filter 异常也统一走 ErrorFilter 路径
            return failedWith(request, e);
        }

        // 4. 代理转发 → 后置过滤器 → 异常过滤器（异步编排）
        return proxyService.execute(request)
                .thenApply(response -> {
                    circuitBreakerManager.record(request.getAttribute("routeId"), response.getStatus() < 400, request.getAttribute("circuitStatus"));
                    return executePostFilters(request, response);
                })
                .exceptionally(ex -> executeErrorFilters(request, ex));
    }

    /**
     * 构造失败 Future 并经过异常过滤器处理
     */
    private CompletableFuture<GatewayResponse> failedWith(GatewayRequest request, Throwable ex) {
        return CompletableFuture.<GatewayResponse>failedFuture(ex)
                .exceptionally(e -> executeErrorFilters(request, e));
    }

    /**
     * 添加过滤器
     */
    public void addFilter(AbstractGatewayFilter filter) {
        if (!filter.isEnabled()) {
            return;
        }
        switch (filter.getPhase()) {
            case PRE -> preFilters.add(filter);
            case POST -> postFilters.add(filter);
            case ERROR -> errorFilters.add(filter);
        }
    }

    /**
     * 批量添加过滤器并排序
     */
    public void addFilters(List<AbstractGatewayFilter> filters) {
        filters.forEach(this::addFilter);
        sortFilters();
    }

    /**
     * 对过滤器列表排序
     */
    public void sortFilters() {
        Collections.sort(preFilters);
        Collections.sort(postFilters);
        Collections.sort(errorFilters);
    }

    /**
     * 清理限流器
     */
    public void clearRateLimiters() {
        for (AbstractGatewayFilter filter : preFilters) {
            if (filter instanceof RateLimitFilter rlf) {
                rlf.clearLimiters();
            }
        }
    }

    /**
     * 记录过滤器耗时到 request 上下文
     *
     * @param request   请求
     * @param filterId  过滤器ID
     * @param startTime 开始时间戳(ms)
     */
    @SuppressWarnings("unchecked")
    private void recordFilterTime(GatewayRequest request, String filterId, long startTime) {
        long elapsed = System.currentTimeMillis() - startTime;
        List<String> filterLogs = request.getAttribute("filterLogs");
        if (filterLogs != null) {
            filterLogs.add(filterId + "=" + elapsed + "ms");
        }
    }

    /**
     * 执行前置过滤器
     *
     * @return 不为 null 表示中断链路（如限流拒绝）
     */
    private GatewayResponse executePreFilters(GatewayRequest request) {
        logFilter.preFilter(request);

        for (AbstractGatewayFilter filter : preFilters) {
            long start = System.currentTimeMillis();
            try {
                GatewayResponse resp = filter.preFilter(request);
                recordFilterTime(request, filter.getId(), start);
                if (resp != null) {
                    return resp;
                }
            } catch (Exception e) {
                recordFilterTime(request, filter.getId(), start);
                logFilter.printPartialLog(request, filter.getId(), "pre");
                throw e;
            }
        }
        return null;
    }

    /**
     * 执行后置过滤器
     */
    private GatewayResponse executePostFilters(GatewayRequest request, GatewayResponse response) {
        GatewayResponse current = response;

        for (AbstractGatewayFilter filter : postFilters) {
            long start = System.currentTimeMillis();
            try {
                GatewayResponse resp = filter.postFilter(request, current);
                recordFilterTime(request, filter.getId(), start);
                current = (resp != null) ? resp : current;
            } catch (Exception e) {
                recordFilterTime(request, filter.getId(), start);
                logFilter.printPartialLog(request, filter.getId(), "post");
                throw e;
            }
        }

        // 监控过滤器（POST 阶段，记录成功请求）
        metricFilter.postFilter(request, current);

        return logFilter.postFilter(request, current);
    }

    /**
     * 执行异常过滤器
     */
    private GatewayResponse executeErrorFilters(GatewayRequest request, Throwable ex) {
        logFilter.printPartialLog(request, null, "forward");

        Throwable cause = (ex.getCause() != null) ? ex.getCause() : ex;

        for (AbstractGatewayFilter filter : errorFilters) {
            long start = System.currentTimeMillis();
            try {
                GatewayResponse resp = filter.errorFilter(request, cause);
                recordFilterTime(request, filter.getId(), start);
                if (resp != null) {
                    // 监控过滤器（ERROR 阶段，记录异常请求）
                    metricFilter.errorFilter(request, cause);
                    return resp;
                }
            } catch (Exception e) {
                recordFilterTime(request, filter.getId(), start);
                log.error("异常过滤器 {} 执行异常: {}", filter.getId(), e.getMessage(), e);
            }
        }

        // 兜底：ErrorFilter 未注册或未返回响应时，构造基本错误响应
        int status = (cause instanceof GatewayBusinessException gex)
                ? gex.getStatusCode() : 500;
        String message = cause.getMessage() != null ? cause.getMessage() : "Internal Server Error";
        String json = String.format("{\"requestId\":\"%s\",\"status\":%d,\"message\":\"%s\"}",
                request.getRequestId(), status, message);

        GatewayResponse errorResponse = GatewayResponse.builder()
                .requestId(request.getRequestId())
                .status(status)
                .body(json.getBytes(StandardCharsets.UTF_8))
                .build();

        // 监控过滤器（ERROR 阶段，记录异常请求）
        metricFilter.errorFilter(request, cause);

        return errorResponse;
    }
}
