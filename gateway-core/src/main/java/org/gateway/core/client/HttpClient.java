package org.gateway.core.client;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.CompletableFuture;


import org.asynchttpclient.AsyncHandler;
import org.asynchttpclient.AsyncHttpClient;
import org.asynchttpclient.AsyncHttpClientConfig;
import org.asynchttpclient.BoundRequestBuilder;
import org.asynchttpclient.DefaultAsyncHttpClient;
import org.asynchttpclient.DefaultAsyncHttpClientConfig;
import org.asynchttpclient.HttpResponseBodyPart;
import org.asynchttpclient.HttpResponseStatus;
import org.asynchttpclient.ListenableFuture;
import org.asynchttpclient.Response;
import org.gateway.common.model.GatewayRequest;
import org.gateway.common.model.GatewayResponse;
import org.gateway.common.model.HttpBodyStream;
import org.gateway.core.bean.BeanContainer;
import org.gateway.core.bean.Component;

import io.netty.channel.EventLoopGroup;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class HttpClient implements Component {
    private AsyncHttpClient client;

    private HttpClient(EventLoopGroup group) {
        if (group == null) {
            throw new IllegalArgumentException("EventLoopGroup cannot be null");
        }
        // 构建可复用的配置
        AsyncHttpClientConfig config = new DefaultAsyncHttpClientConfig.Builder()
            .setEventLoopGroup(group) // 核心：复用线程池
            .setConnectTimeout(5000)      // 连接超时 5s
            .setReadTimeout(30000)        // 读超时 30s，与 ReadTimeoutHandler 对齐
            .setMaxConnections(500)
            .setMaxConnectionsPerHost(100)
            .setKeepAlive(true)
            .setPooledConnectionIdleTimeout(60000) // 空闲连接 60s 回收
            .build();
        this.client = new DefaultAsyncHttpClient(config);

        BeanContainer.registerBean(this);

        log.info("Http客户端初始化完成");
    }


    public CompletableFuture<GatewayResponse> forwardRequest(GatewayRequest request, String toUrl) {
        BoundRequestBuilder builder = prepareRequest(request, toUrl);

        // QueryParam 必须先附加：流式分支提前返回，否则会丢失查询参数
        if (request.getQueryParams() != null) {
            request.getQueryParams()
                    .forEach(builder::addQueryParam);
        }

        // 流式请求（SSE / chunked）：Accept: text/event-stream 或路由显式 streaming，逐块透传不缓冲
        if (isStreamingRequest(request)) {
            return forwardStreaming(request, builder);
        }

        // Body
        if (request.getBody() != null
                && request.getBody().length > 0) {
            builder.setBody(request.getBody());
        }

        CompletableFuture<GatewayResponse> cf = new CompletableFuture<>();
        ListenableFuture<Response> future = builder.execute();

        // 异步回调：在当前EventLoop线程执行，无线程切换
        future.addListener(() -> {
            try {
                Response response = future.get();
                GatewayResponse gatewayResponse = GatewayResponse.builder()
                        .requestId(request.getRequestId())
                        .status(response.getStatusCode())
                        .headers(response.getHeaders().entries().stream()
                                .collect(java.util.stream.Collectors.toMap(
                                        Map.Entry::getKey,
                                        Map.Entry::getValue,
                                        (v1, v2) -> v2)))
                        .body(response.getResponseBodyAsBytes())
                        .build();
                cf.complete(gatewayResponse);
            } catch (Exception e) {
                cf.completeExceptionally(e);
            }
        }, Runnable::run);

        return cf;
    }

    /**
     * 构建上游请求：透传头 + 代理头覆盖 + INLINE 认证注入 + X-Real-IP/XFF 重写
     */
    private BoundRequestBuilder prepareRequest(GatewayRequest request, String toUrl) {
        BoundRequestBuilder builder = client.prepare(request.getMethod().name(), toUrl);

        // INLINE 认证模式注入的用户信息头（X-User-Id 等，覆盖客户端同名字段防止伪造）
        Map<String, String> inlineHeaders = request.getAttribute("inlineHeaders");

        // Header：先透传原始头，再覆盖代理相关头
        if (request.getHeaders() != null) {
            request.getHeaders().forEach((key, value) -> {
                // 跳过原始 X-Forwarded-For / X-Real-IP，后续单独覆盖
                if ("X-Forwarded-For".equalsIgnoreCase(key) || "X-Real-IP".equalsIgnoreCase(key)) {
                    return;
                }
                // INLINE 注入头覆盖客户端同名头
                if (inlineHeaders != null && inlineHeaders.containsKey(key)) {
                    return;
                }
                builder.addHeader(key, value);
            });
        }

        // 注入用户信息头
        if (inlineHeaders != null) {
            inlineHeaders.forEach(builder::addHeader);
        }

        // 覆盖 X-Real-IP：真实客户端 IP
        String realIp = request.getRemoteAddress();
        if (realIp != null) {
            builder.addHeader("X-Real-IP", realIp);
        }

        // 覆盖 X-Forwarded-For：追加 TCP 源地址和网关 IP
        String tcpRemote = request.getAttribute("tcpRemoteAddress");
        String gatewayIp = request.getAttribute("gatewayIp");
        StringJoiner xffJoiner = new StringJoiner(", ");
        if (realIp != null) {
            xffJoiner.add(realIp);
        }
        if (tcpRemote != null && !tcpRemote.equals(realIp)) {
            xffJoiner.add(tcpRemote);
        }
        if (gatewayIp != null) {
            xffJoiner.add(gatewayIp);
        }
        builder.addHeader("X-Forwarded-For", xffJoiner.toString());

        return builder;
    }

    /**
     * 判断请求是否需要流式透传：
     * - 请求 Accept 包含 text/event-stream（SSE）
     * - 或路由显式声明 streaming=true（任意 chunked 流）
     */
    private boolean isStreamingRequest(GatewayRequest request) {
        var route = request.<org.gateway.common.model.RouteDefinition>getAttribute("route");
        if (route != null && Boolean.TRUE.equals(route.getStreaming())) {
            return true;
        }
        String accept = request.getHeaders() == null ? null : request.getHeaders().get("Accept");
        return accept != null && accept.contains("text/event-stream");
    }

    /**
     * 流式转发：上游逐 BodyPart 送达，经 HttpBodyStream 直接透传到客户端写出回调。
     * 流式请求关闭 AHC 请求/读超时（SSE 如 LLM 输出可能长时间静默），
     * 生命周期由下游连接关闭与客户端断开共同决定。
     */
    private CompletableFuture<GatewayResponse> forwardStreaming(GatewayRequest request, BoundRequestBuilder builder) {
        CompletableFuture<GatewayResponse> cf = new CompletableFuture<>();
        HttpBodyStream bodyStream = new HttpBodyStream();

        builder.setRequestTimeout(0).setReadTimeout(0);

        builder.execute(new AsyncHandler<GatewayResponse>() {
            private int statusCode = -1;
            private GatewayResponse headerResponse;

            @Override
            public AsyncHandler.State onStatusReceived(HttpResponseStatus status) {
                this.statusCode = status.getStatusCode();
                return AsyncHandler.State.CONTINUE;
            }

            @Override
            public AsyncHandler.State onHeadersReceived(io.netty.handler.codec.http.HttpHeaders headers) {
                Map<String, String> headerMap = new LinkedHashMap<>();
                for (Map.Entry<String, String> entry : headers) {
                    // 分块/长度/连接由网关与下游连接自身管理，上游字段不下发
                    if ("Transfer-Encoding".equalsIgnoreCase(entry.getKey())
                            || "Content-Length".equalsIgnoreCase(entry.getKey())
                            || "Connection".equalsIgnoreCase(entry.getKey())
                            || "Keep-Alive".equalsIgnoreCase(entry.getKey())) {
                        continue;
                    }
                    headerMap.putIfAbsent(entry.getKey(), entry.getValue());
                }

                this.headerResponse = GatewayResponse.builder()
                        .requestId(request.getRequestId())
                        .status(statusCode)
                        .headers(headerMap)
                        .streaming(true)
                        .bodyStream(bodyStream)
                        .build();
                // 响应头先返回，Body 后续逐块透传
                cf.complete(headerResponse);
                return AsyncHandler.State.CONTINUE;
            }

            @Override
            public AsyncHandler.State onBodyPartReceived(HttpResponseBodyPart bodyPart) {
                bodyStream.onPart(bodyPart.getBodyPartBytes());
                return AsyncHandler.State.CONTINUE;
            }

            @Override
            public GatewayResponse onCompleted() {
                bodyStream.finish(null);
                return headerResponse;
            }

            @Override
            public void onThrowable(Throwable t) {
                if (!cf.isDone()) {
                    // 响应头未返回：视为转发失败，允许上层重试/错误处理
                    cf.completeExceptionally(t);
                } else {
                    // 流中途断开：通知下游关闭连接
                    bodyStream.finish(t);
                }
            }
        });

        return cf;
    }


    public static void register(EventLoopGroup group) {
        new HttpClient(group);
    }

    public AsyncHttpClient getClient() {
        return client;
    }

    /**
     * 关闭 HTTP 客户端，释放相关资源
     */
    public static void closeClient() {
        // 获取已注册的 HttpClient 实例
        HttpClient httpClient = BeanContainer.getBean(HttpClient.class);
        if (httpClient != null && httpClient.client != null) {
            try {
                httpClient.client.close();
                log.info("Http客户端已关闭");
            } catch (Exception e) {
                log.error("关闭Http客户端时发生异常", e);
            }
        } else {
            log.warn("Http客户端未初始化或已关闭");
        }
    }
}
