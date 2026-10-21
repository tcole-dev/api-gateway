package org.gateway.core.util;

import java.nio.charset.StandardCharsets;

import javax.crypto.SecretKey;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

/**
 * JWT 工具类
 * 负责解析和验证 JWT Token
 */
public class JwtUtil {

    private final SecretKey signingKey;

    /* 当前使用 HAMC-SHA 加密签名算法（对称加密），后续可改为RS256非对称加密 */
    public JwtUtil(String secret) {
        this.signingKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 解析并验证 JWT Token
     *
     * @param token JWT Token（不含 Bearer 前缀）
     * @return Claims（包含 subject、expiration 等声明）
     * @throws JwtException 验证失败（签名无效、Token 过期等）
     */
    public Claims parseToken(String token) throws JwtException {
        return Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    /**
     * 提取用户ID（subject）
     */
    public String getUserId(Claims claims) {
        return claims.getSubject();
    }

    /**
     * 从 Authorization header 提取 Token
     * <p>
     * 兼容两种格式："Bearer <token>" 与裸 token（上游服务自带令牌）
     *
     * @param authorization Authorization header 值
     * @return Token 字符串，header 缺失返回 null
     */
    public static String extractToken(String authorization) {
        if (authorization == null) {
            return null;
        }
        String token = authorization.startsWith("Bearer ")
                ? authorization.substring(7) : authorization;
        return token.isBlank() ? null : token.trim();
    }

    /**
     * 判断令牌是否为 JWT 格式（header.payload.signature 三段式）
     * <p>
     * 非 JWT 令牌（如上游服务的 Redis 会话令牌）无法在网关验签，
     * 一律按透传处理，由上游自行校验。
     */
    public static boolean isJwt(String token) {
        if (token == null) {
            return false;
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Claims 的可注入 HTTP 头序列化：去除换行与不可打印字符，防止头注入/编码异常
     */
    public static String toHeaderValue(Object value) {
        if (value == null) {
            return "";
        }
        String text = value.toString();
        return text.chars()
                .filter(c -> c >= 0x20 && c <= 0x7E)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString();
    }
}
