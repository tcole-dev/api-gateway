package org.gateway.core.discovery;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.gateway.common.config.GatewayConfig.NacosConfig;
import org.gateway.common.model.ServiceInstance;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;

import lombok.extern.slf4j.Slf4j;

/**
 * Nacos 服务发现客户端
 * <p>
 * 通过 Nacos OpenAPI v1 拉取服务列表与实例列表（无 SDK 依赖）：
 * - GET /nacos/v1/ns/service/list  → 服务名列表
 * - GET /nacos/v1/ns/instance/list → 指定服务的健康实例列表
 * <p>
 * Nacos 开启鉴权时自动通过 /nacos/v1/auth/login 获取 accessToken 并附加到请求。
 */
@Slf4j
public class NacosDiscoveryClient {

    private final NacosConfig config;

    private final HttpClient http;

    /** 认证令牌（Nacos 开启鉴权时使用） */
    private volatile String accessToken;

    public NacosDiscoveryClient(NacosConfig config) {
        this.config = config;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(3000))
                .build();
    }

    /**
     * 拉取注册中心上的服务名列表
     *
     * @param pageSize 每页数量（Nacos 单页上限一般为 100）
     * @return 服务名列表（不含分组前缀）
     */
    public List<String> listServices(int pageSize) {
        JSONObject body = getJson("/nacos/v1/ns/service/list", Map.of(
                "pageNo", "1",
                "pageSize", String.valueOf(Math.max(1, Math.min(pageSize, 100))),
                "groupName", safe(config.getGroup()),
                "namespaceId", safe(config.getNamespace())
        ));

        List<String> services = new ArrayList<>();
        JSONArray doms = body.getJSONArray("doms");
        if (doms != null) {
            for (int i = 0; i < doms.size(); i++) {
                String name = doms.getString(i);
                // 返回的服务名可能带 "group@@service" 前缀，去掉分组部分
                if (name != null) {
                    int idx = name.indexOf("@@");
                    services.add(idx >= 0 ? name.substring(idx + 2) : name);
                }
            }
        }
        return services;
    }

    /**
     * 拉取指定服务的健康实例列表
     *
     * @param serviceName 服务名
     * @return 实例列表（healthy 过滤不在此处做，由调用方决定）
     */
    public List<ServiceInstance> listInstances(String serviceName) {
        JSONObject body = getJson("/nacos/v1/ns/instance/list", Map.of(
                "serviceName", serviceName,
                "groupName", safe(config.getGroup()),
                "namespaceId", safe(config.getNamespace())
        ));

        List<ServiceInstance> instances = new ArrayList<>();
        JSONArray hosts = body.getJSONArray("hosts");
        if (hosts == null) {
            return instances;
        }

        for (int i = 0; i < hosts.size(); i++) {
            JSONObject host = hosts.getJSONObject(i);
            if (host == null || !host.getBooleanValue("enabled", true)) {
                continue;
            }
            ServiceInstance inst = new ServiceInstance();
            // instanceId 统一为 service-ip:port，避免 Nacos 原生 ID 中含 # 等特殊字符
            inst.setInstanceId(serviceName + "-" + host.getString("ip") + ":" + host.getIntValue("port"));
            inst.setServiceId(serviceName);
            inst.setHost(host.getString("ip"));
            inst.setPort(host.getIntValue("port"));
            // Nacos 权重为 double（默认 1.0），映射为正整数参与平滑加权轮询
            double nacosWeight = host.getDoubleValue("weight");
            inst.setWeight(nacosWeight > 0 ? (int) Math.max(1, Math.round(nacosWeight)) : 1);
            inst.setHealthy(host.getBooleanValue("healthy"));
            inst.setScheme(safe(config.getDefaultScheme()));
            instances.add(inst);
        }
        return instances;
    }

    // ==================== 内部方法 ====================

    /**
     * GET json（带 accessToken 自动附加与登录重试）
     */
    private JSONObject getJson(String path, Map<String, String> params) {
        JSONObject result = doGet(path, params, true);
        if (result == null) {
            throw new DiscoveryException("Nacos OpenAPI 响应为空: " + path, null);
        }
        return result;
    }

    private JSONObject doGet(String path, Map<String, String> params, boolean retryWithAuth) {
        StringBuilder url = new StringBuilder(baseUrl()).append(path).append('?');
        Map<String, String> allParams = new HashMap<>(params);
        if (accessToken != null) {
            allParams.put("accessToken", accessToken);
        }
        boolean first = true;
        for (Map.Entry<String, String> entry : allParams.entrySet()) {
            if (!first) {
                url.append('&');
            }
            first = false;
            url.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
               .append('=')
               .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url.toString()))
                .timeout(Duration.ofMillis(3000))
                .GET()
                .build();

        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            int code = response.statusCode();
            // 开启鉴权后未带 token 返回 403，先登录再重试一次
            if (code == 403 && retryWithAuth && authenticate()) {
                return doGet(path, params, false);
            }
            if (code != 200) {
                throw new DiscoveryException("Nacos OpenAPI 响应码 " + code + ": " + path);
            }
            String body = response.body();
            if (body == null || body.isBlank()) {
                throw new DiscoveryException("Nacos OpenAPI 响应为空: " + path);
            }
            return JSON.parseObject(body);
        } catch (DiscoveryException e) {
            throw e;
        } catch (Exception e) {
            throw new DiscoveryException("调用 Nacos OpenAPI 失败: " + path + ", " + e.getMessage(), e);
        }
    }

    /**
     * 登录获取 accessToken（未配置用户名密码或登录失败返回 false）
     */
    private boolean authenticate() {
        String username = config.getUsername();
        String password = config.getPassword();
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            return false;
        }
        String form = "username=" + URLEncoder.encode(username, StandardCharsets.UTF_8)
                + "&password=" + URLEncoder.encode(password, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + "/nacos/v1/auth/login"))
                .timeout(Duration.ofMillis(3000))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return false;
            }
            JSONObject body = JSON.parseObject(response.body());
            String token = body.getString("accessToken");
            if (token != null && !token.isBlank()) {
                this.accessToken = token;
                log.info("Nacos 鉴权成功，已获取 accessToken");
                return true;
            }
            return false;
        } catch (Exception e) {
            log.warn("Nacos 鉴权失败: {}", e.getMessage());
            return false;
        }
    }

    private String baseUrl() {
        String serverAddr = config.getServerAddr() == null || config.getServerAddr().isBlank()
                ? "127.0.0.1:8848" : config.getServerAddr();
        if (!serverAddr.startsWith("http://") && !serverAddr.startsWith("https://")) {
            serverAddr = "http://" + serverAddr;
        }
        while (serverAddr.endsWith("/")) {
            serverAddr = serverAddr.substring(0, serverAddr.length() - 1);
        }
        return serverAddr;
    }

    /** null → 空串 */
    private String safe(String value) {
        return value == null ? "" : value;
    }

    /**
     * 服务发现异常（统一包装为受检级别异常，由轮询方决定是否保留旧快照）
     */
    public static class DiscoveryException extends RuntimeException {
        public DiscoveryException(String message) {
            super(message);
        }

        public DiscoveryException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
