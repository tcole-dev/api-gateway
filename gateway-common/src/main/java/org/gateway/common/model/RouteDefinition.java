package org.gateway.common.model;

import java.util.List;

import com.alibaba.fastjson2.JSON;

import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class RouteDefinition {

    private boolean enabled;

    // 路由服务ID，如 user-service
    private String routeId;

    // 路由匹配规则，如 /user/**
    private String path;

    // 该条路由所选择的“可选过滤器”
    // private List<FilterDefinition> filters;

    // 后端服务实例列表
    private List<ServiceInstance> serviceInstances;

    // 匹配优先级，数值越大优先级越高
    private int order;
 
    // 限流规则，单位：每秒允许的请求数
    private int limit;

    // 认证路径列表：null/空=不认证，["*"]=全路径认证，["/api/user/**","/web/login"]=指定路径认证
    private List<String> authPaths;

    // 熔断阈值，单位：百分比，超过该值则触发熔断
    private int circuitBreakerLimit;

    // 服务发现：绑定的注册中心服务名（如 hmdp-shop）。
    // 非空时实例列表由网关从 Nacos 实时拉取，serviceInstances 仅作为注册中心不可用时的静态兜底
    private String discoveryServiceId;

    // 认证模式：PASS_THROUGH=网关验签后令牌透传（默认）；INLINE=网关解析令牌并绑定用户信息请求头
    private String authMode;

    // 是否按流式响应透传（SSE / chunked），null/false 时按完整响应缓冲
    private Boolean streaming;

    public static RouteDefinition fromJson(String json) {
        return JSON.parseObject(json, RouteDefinition.class);
    }
}
