package org.gateway.common.config;

import java.util.List;

import org.gateway.common.model.RouteDefinition;

import lombok.Data;

@Data
public class GatewayConfig {

    private int nettyPort;

    private String redisAddress;

    private int redisPort;

    private String redisPassword;

    private String jwtSecret;

    private int requestBodyMaxSize;

    private String localRoute;

    private List<String> trustedProxies;

    // 是否启用分布式限流（true=Redis令牌桶，false=单机令牌桶），默认true
    private Boolean distributedRateLimit;

    // TLS 配置（yaml 中的 ssl: 嵌套块）
    private SslConfig ssl = new SslConfig();

    // Nacos 配置（yaml 中的 nacos: 嵌套块）
    private NacosConfig nacos = new NacosConfig();

    /**
     * TLS 配置
     */
    @Data
    public static class SslConfig {
        // 是否启用 HTTPS（true=HTTPS，false=HTTP），默认false
        private Boolean enabled = false;

        // HTTPS 监听端口，默认8443
        private Integer port = 8443;

        // PKCS12 证书文件路径，绝对路径
        private String keyStorePath;

        // 证书密码
        private String keyStorePassword;
    }

    /**
     * Nacos 注册中心配置
     */
    @Data
    public static class NacosConfig {
        // 是否启用服务发现，默认false
        private Boolean enabled = false;

        // Nacos 服务端地址，如 127.0.0.1:8848
        private String serverAddr = "127.0.0.1:8848";

        // 命名空间ID（public 为默认命名空间）
        private String namespace = "public";

        // 分组名
        private String group = "DEFAULT_GROUP";

        // 认证信息（Nacos 开启鉴权时需要）
        private String username;

        private String password;

        // 实例拉取间隔，单位毫秒，默认5000
        private Long pollIntervalMs = 5000L;

        // 拉取到的实例默认协议，默认http
        private String defaultScheme = "http";

        // Nacos 不可达时是否沿用上一次快照，默认true
        private Boolean keepStaleSnapshot = true;

        // 兜底路由：Redis 与本地路由文件都没有路由时启用
        private List<RouteDefinition> fallbackRoutes;

        // 额外订阅的服务名（不影响路由解析，仅用于预热快照/Admin 展示）
        private List<String> serviceIds;
    }
}
