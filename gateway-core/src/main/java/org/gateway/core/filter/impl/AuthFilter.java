package org.gateway.core.filter.impl;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.gateway.common.config.GatewayConfig;
import org.gateway.common.enums.FilterPhase;
import org.gateway.common.enums.FilterType;
import org.gateway.common.exception.UnauthorizedException;
import org.gateway.common.model.GatewayRequest;
import org.gateway.common.model.GatewayResponse;
import org.gateway.common.model.RouteDefinition;
import org.gateway.core.bean.BeanContainer;
import org.gateway.core.filter.AbstractGatewayFilter;
import org.gateway.core.util.JwtUtil;
import org.gateway.core.util.PathMatcher;

import com.alibaba.fastjson2.JSON;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import lombok.extern.slf4j.Slf4j;

/**
 * 认证过滤器
 * 基于 JWT 的请求认证，按路由维度配置认证路径
 *
 * 认证规则（RouteDefinition.auth）：
 * - null / 空列表：不认证，直接放行
 * - ["*"]：全部路径需要认证
 * - ["/api/user/**", "/web/login"]：指定路径需要认证，支持 * 和 ** 通配
 *
 * 认证流程：
 * 1. 检查当前请求路径是否命中认证规则
 * 2. 从 Authorization header 提取 Bearer Token
 * 3. 使用 JwtUtil 解析并验证签名和过期时间
 * 4. 验证通过后将 userId 写入请求上下文
 * 5. 验证失败抛出 UnauthorizedException，由 ErrorFilter 构造 401 响应
 */
@Slf4j
public class AuthFilter extends AbstractGatewayFilter {

    private final JwtUtil jwtUtil;

    public AuthFilter() {
        super("auth-filter", FilterType.AUTH, FilterPhase.PRE, 5);
        GatewayConfig config = BeanContainer.getBean(GatewayConfig.class);
        this.jwtUtil = new JwtUtil(config.getJwtSecret());
    }

    @Override
    public GatewayResponse preFilter(GatewayRequest request) {
        RouteDefinition route = request.getAttribute("route");

        // 未配置 auth 或空列表，直接放行
        if (route == null || route.getAuthPaths() == null || route.getAuthPaths().isEmpty()) {
            return null;
        }

        // 判断当前路径是否需要认证
        if (!needAuth(route.getAuthPaths(), request.getPath())) {
            return null;
        }

        // 提取 Token（兼容 "Bearer xxx" 与裸 token 两种格式）
        String authorization = request.getHeaders().get("Authorization");
        String token = JwtUtil.extractToken(authorization);
        if (token == null) {
            log.warn("[{}] 认证失败: 缺少 Authorization header, path={}",
                    request.getRequestId(), request.getPath());
            throw new UnauthorizedException("Missing or invalid Authorization header");
        }

        // 非 JWT 令牌（上游 Redis 会话令牌等）无法在网关验签，一律透传由上游校验
        if (!JwtUtil.isJwt(token)) {
            request.setAttribute("token", token);
            log.debug("[{}] 非 JWT 令牌，透传上游校验: tokenPrefix={}",
                    request.getRequestId(), token.substring(0, Math.min(8, token.length())));
            return null;
        }

        // 解析并验证 Token（签名 + 过期时间）
        Claims claims;
        try {
            claims = jwtUtil.parseToken(token);
        } catch (ExpiredJwtException e) {
            log.warn("[{}] 认证失败: Token 已过期, path={}", request.getRequestId(), request.getPath());
            throw new UnauthorizedException("Token expired");
        } catch (JwtException e) {
            log.warn("[{}] 认证失败: Token 无效, path={}, reason={}",
                    request.getRequestId(), request.getPath(), e.getMessage());
            throw new UnauthorizedException("Invalid token: " + e.getMessage());
        }

        String userId = claims.getSubject();
        if (userId == null || userId.isEmpty()) {
            log.warn("[{}] 认证失败: Token 中缺少用户标识", request.getRequestId());
            throw new UnauthorizedException("Invalid token: missing subject");
        }

        // 认证通过，写入上下文
        request.setAttribute("userId", userId);
        request.setAttribute("token", token);

        // INLINE 模式：网关解析令牌，将 uid 等用户信息绑定到请求头，供上游服务直接使用
        if ("INLINE".equalsIgnoreCase(
                route.getAuthMode() == null ? "PASS_THROUGH" : route.getAuthMode())) {
            Map<String, String> inlineHeaders = new LinkedHashMap<>();
            inlineHeaders.put("X-User-Id", JwtUtil.toHeaderValue(userId));
            String name = claims.get("username", String.class);
            if (name == null) {
                name = claims.get("nickname", String.class);
            }
            if (name != null && !name.isEmpty()) {
                inlineHeaders.put("X-User-Name", JwtUtil.toHeaderValue(name));
            }
            inlineHeaders.put("X-Auth-Claims", JwtUtil.toHeaderValue(JSON.toJSONString(claims)));
            request.setAttribute("inlineHeaders", inlineHeaders);
            log.debug("[{}] 认证通过(INLINE): userId={}, 注入头 {}", request.getRequestId(), userId, inlineHeaders.keySet());
        } else {
            log.debug("[{}] 认证通过(透传): userId={}", request.getRequestId(), userId);
        }
        return null;
    }

    /**
     * 判断请求路径是否需要认证
     *
     * @param authPaths 认证路径列表
     * @param path      请求路径，如 /api/user/123
     * @return true 需要认证，false 不需要
     */
    private boolean needAuth(List<String> authPaths, String path) {
        // ["*"] 特殊标记：全部路径需要认证
        if (authPaths.size() == 1 && "*".equals(authPaths.get(0))) {
            return true;
        }

        for (String pattern : authPaths) {
            if (PathMatcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }
}
