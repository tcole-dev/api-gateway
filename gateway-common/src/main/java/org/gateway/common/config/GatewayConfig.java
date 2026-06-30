package org.gateway.common.config;

import java.util.List;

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

    // 是否启用 HTTPS（true=HTTPS，false=HTTP），默认false
    private Boolean sslEnabled;

    // HTTPS 监听端口，默认8443
    private Integer sslPort;

    // PKCS12 证书文件路径，绝对路径
    private String sslKeyStorePath;

    // 证书密码
    private String sslKeyStorePassword;
}
