package org.gateway.admin.service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Nacos 注册中心客户端（Admin 侧）
 * <p>
 * 通过 Nacos OpenAPI v1 拉取服务列表与实例列表，
 * 供管理端"服务发现"页展示，也用于路由绑定 discoveryServiceId 时的校验。
 */
@Slf4j
@Service
public class NacosClientService {

    @Value("${nacos.serverAddr:127.0.0.1:8848}")
    private String serverAddr;

    @Value("${nacos.namespace:}")
    private String namespace;

    @Value("${nacos.group:HMDP}")
    private String group;

    @Value("${nacos.username:}")
    private String username;

    @Value("${nacos.password:}")
    private String password;

    private volatile String accessToken;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    /** 服务名视图 */
    public record ServiceInfo(String name, int instanceCount, boolean healthy) {}

    /** 实例视图 */
    public record InstanceInfo(String instanceId, String host, int port, double weight, boolean healthy) {}

    /**
     * 服务列表 + 各服务实例明细
     */
    public Map<String, List<InstanceInfo>> listServicesWithInstances() {
        Map<String, List<InstanceInfo>> result = new LinkedHashMap<>();
        for (String name : listServiceNames()) {
            List<InstanceInfo> instances;
            try {
                instances = listInstances(name);
            } catch (Exception e) {
                log.warn("服务 {} 实例拉取失败: {}", name, e.getMessage());
                instances = List.of();
            }
            result.put(name, instances);
        }
        return result;
    }

    /**
     * 服务名列表
     */
    public List<String> listServiceNames() {
        JSONObject body = getJson("/nacos/v1/ns/service/list", Map.of(
                "pageNo", "1",
                "pageSize", "100",
                "groupName", group,
                "namespaceId", namespace));

        List<String> services = new ArrayList<>();
        JSONArray doms = body.getJSONArray("doms");
        if (doms != null) {
            for (int i = 0; i < doms.size(); i++) {
                String name = doms.getString(i);
                if (name != null) {
                    int idx = name.indexOf("@@");
                    services.add(idx >= 0 ? name.substring(idx + 2) : name);
                }
            }
        }
        return services;
    }

    /**
     * 服务实例列表（含不健康实例，由前端标记）
     */
    public List<InstanceInfo> listInstances(String serviceName) {
        JSONObject body = getJson("/nacos/v1/ns/instance/list", Map.of(
                "serviceName", serviceName,
                "groupName", group,
                "namespaceId", namespace));

        List<InstanceInfo> instances = new ArrayList<>();
        JSONArray hosts = body.getJSONArray("hosts");
        if (hosts == null) {
            return instances;
        }
        for (int i = 0; i < hosts.size(); i++) {
            JSONObject host = hosts.getJSONObject(i);
            instances.add(new InstanceInfo(
                    host.getString("instanceId"),
                    host.getString("ip"),
                    host.getIntValue("port"),
                    host.getDoubleValue("weight"),
                    host.getBooleanValue("healthy")));
        }
        return instances;
    }

    // ==================== 内部方法 ====================

    private JSONObject getJson(String path, Map<String, String> params) {
        Map<String, String> allParams = new HashMap<>(params);
        if (accessToken != null && !accessToken.isBlank()) {
            allParams.put("accessToken", accessToken);
        }

        StringBuilder url = new StringBuilder(baseUrl()).append(path).append('?');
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
                .timeout(Duration.ofSeconds(3))
                .GET()
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 403) {
                if (authenticate()) {
                    return getJson(path, params);
                }
                throw new IllegalStateException("Nacos 鉴权失败（403）");
            }
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Nacos 响应码 " + response.statusCode());
            }
            return JSON.parseObject(response.body());
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("调用 Nacos 失败: " + e.getMessage(), e);
        }
    }

    private boolean authenticate() {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            return false;
        }
        String form = "username=" + URLEncoder.encode(username, StandardCharsets.UTF_8)
                + "&password=" + URLEncoder.encode(password, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + "/nacos/v1/auth/login"))
                .timeout(Duration.ofSeconds(3))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return false;
            }
            String token = JSON.parseObject(response.body()).getString("accessToken");
            if (token != null && !token.isBlank()) {
                this.accessToken = token;
                return true;
            }
            return false;
        } catch (Exception e) {
            log.warn("Nacos 鉴权失败: {}", e.getMessage());
            return false;
        }
    }

    private String baseUrl() {
        String addr = serverAddr == null || serverAddr.isBlank() ? "127.0.0.1:8848" : serverAddr;
        if (!addr.startsWith("http://") && !addr.startsWith("https://")) {
            addr = "http://" + addr;
        }
        while (addr.endsWith("/")) {
            addr = addr.substring(0, addr.length() - 1);
        }
        return addr;
    }

    public String getServerAddr() {
        return serverAddr;
    }

    public String getGroup() {
        return group;
    }

    public String getNamespace() {
        return namespace;
    }
}
