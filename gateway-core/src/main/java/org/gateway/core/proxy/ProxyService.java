package org.gateway.core.proxy;

import java.net.ConnectException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

import org.gateway.common.enums.HttpMethodEnum;
import org.gateway.common.exception.GatewayBusinessException;
import org.gateway.common.exception.RouteNotFoundException;
import org.gateway.common.exception.ServiceUnavailableException;
import org.gateway.common.model.GatewayRequest;
import org.gateway.common.model.GatewayResponse;
import org.gateway.common.model.RouteDefinition;
import org.gateway.common.model.ServiceInstance;
import org.gateway.core.bean.BeanContainer;
import org.gateway.core.bean.Component;
import org.gateway.core.balance.BalanceLoader;
import org.gateway.core.client.HttpClient;

/**
 * 代理服务
 * 封装完整的代理转发流程：路由匹配 → 负载均衡 → 请求转发
 * 支持失败重试：自动切换实例，直到成功或所有实例尝试完毕
 */
public class ProxyService implements Component {

    private final BalanceLoader balanceLoader;
    private final HttpClient httpClient;

    public ProxyService() {
        this.balanceLoader = BeanContainer.getBean(BalanceLoader.class);
        this.httpClient = BeanContainer.getBean(HttpClient.class);
    }

    /**
     * 执行代理转发（带重试）
     * <p>
     * 重试策略：
     * - 只对幂等请求（GET/HEAD）重试，避免 POST/PUT 产生副作用
     * - 失败时切换实例，不重复选择同一个
     * - 所有实例尝试完毕后抛出异常
     *
     * @param request 请求（已包含路由信息，由 FilterChain 提前匹配）
     * @return 异步后端响应
     */
    public CompletableFuture<GatewayResponse> execute(GatewayRequest request) {
        // 从请求上下文获取路由信息（FilterChain 已提前匹配并写入）
        RouteDefinition route = request.getAttribute("route");
        if (route == null) {
            return CompletableFuture.failedFuture(new RouteNotFoundException(request.getPath()));
        }

        List<ServiceInstance> instances = route.getServiceInstances();
        if (instances == null || instances.isEmpty()) {
            return CompletableFuture.failedFuture(new ServiceUnavailableException(route.getRouteId()));
        }

        // 只对幂等方法重试，POST/PUT 等非幂等方法不重试
        HttpMethodEnum method = request.getMethod();
        boolean retryable = method == HttpMethodEnum.GET || method == HttpMethodEnum.HEAD;

        return doRetry(request, route, instances, new HashSet<>(), retryable);
    }

    /**
     * 递归重试转发
     * <p>
     * 通过 tried 集合记录已尝试实例，避免重复选择
     * 递归终止条件：成功响应 / 所有实例尝试完毕 / 非可重试异常
     */
    private CompletableFuture<GatewayResponse> doRetry(
            GatewayRequest request, 
            RouteDefinition route,
            List<ServiceInstance> instances, 
            Set<String> tried, 
            boolean retryable) {

        // 过滤已尝试实例，选择下一个
        List<ServiceInstance> candidates = instances.stream()
                .filter(i -> !tried.contains(i.getInstanceId()))
                .toList();

        ServiceInstance instance = balanceLoader.select(candidates);
        if (instance == null) {
            return CompletableFuture.failedFuture(new ServiceUnavailableException(route.getRouteId()));
        }

        tried.add(instance.getInstanceId());

        // 记录实例信息到请求上下文（供 LogFilter、MetricFilter 使用）
        request.setAttribute("instance", instance.getHost() + ":" + instance.getPort());

        String toUrl = buildTargetUrl(instance, request);

        return httpClient.forwardRequest(request, toUrl)
                .exceptionally(ex -> {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;

                    // 可重试异常 + 还有未尝试实例 → 递归重试
                    if (retryable && isRetryable(cause) && tried.size() < instances.size()) {
                        return doRetry(request, route, instances, tried, retryable).join();
                    }

                    // 不可重试，抛出异常
                    if (cause instanceof GatewayBusinessException) {
                        throw (GatewayBusinessException) cause;
                    }
                    throw new GatewayBusinessException(502, "Bad Gateway: " + cause.getMessage(), cause);
                });
    }

    /**
     * 判断是否为可重试异常
     * 连接异常、超时异常通常是暂时性故障，切换实例可能恢复
     */
    private boolean isRetryable(Throwable ex) {
        return ex instanceof ConnectException
                || ex instanceof TimeoutException
                || ex instanceof java.io.IOException;
    }

    /**
     * 构建目标 URL（scheme://host:port/path?query）
     */
    private String buildTargetUrl(ServiceInstance instance, GatewayRequest request) {
        StringBuilder sb = new StringBuilder();
        sb.append(instance.getScheme())
          .append("://")
          .append(instance.getHost())
          .append(":")
          .append(instance.getPort())
          .append(request.getPath());

        var params = request.getQueryParams();
        if (params != null && !params.isEmpty()) {
            StringJoiner queryJoiner = new StringJoiner("&");
            for (Map.Entry<String, String> entry : params.entrySet()) {
                String key = URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8);
                String value = URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8);
                queryJoiner.add(key + "=" + value);
            }
            sb.append("?").append(queryJoiner);
        }

        return sb.toString();
    }
}
