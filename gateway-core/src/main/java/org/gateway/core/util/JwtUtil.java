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
     *
     * @param authorization Authorization header 值，格式 "Bearer <token>"
     * @return Token 字符串，格式无效返回 null
     */
    public static String extractToken(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return null;
        }
        return authorization.substring(7);
    }
}
