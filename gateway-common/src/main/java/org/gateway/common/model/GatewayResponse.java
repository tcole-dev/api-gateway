package org.gateway.common.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GatewayResponse {
    // 请求id
    private String requestId;
    // 状态码
    private int status;
    // 响应体（流式响应时为响应头返回时刻的首块，可为空）
    private byte[] body;
    // 响应头
    private Map<String, String> headers;
    // 流式响应标记：true 时 Netty 侧逐块写出 bodyStream，不整包缓冲
    private boolean streaming;
    // 流式响应体（仅 streaming=true 时有效，SSE/chunked 透传载体）
    private HttpBodyStream bodyStream;
    // 时间戳
    private long timestamp;
    // 响应耗时
    private long responseTime;
    // 匹配到的路由id
    private String routeId;
}
