package org.gateway.core.handler;

import java.util.Map;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.util.concurrent.Future;
import lombok.extern.slf4j.Slf4j;

import org.gateway.common.model.GatewayRequest;
import org.gateway.common.model.GatewayResponse;
import org.gateway.core.bean.BeanContainer;
import org.gateway.core.codec.GatewayResponseWriter;
import org.gateway.core.filter.FilterChain;

/**
 * 网关主业务 Handler
 * 职责：调用 FilterChain 执行过滤器链，处理请求和响应；
 * 流式响应（SSE/chunked）走逐块透传路径，普通响应仍整包写出
 */
@Slf4j
public class NettyHttpServerHandler extends SimpleChannelInboundHandler<GatewayRequest> {

    private final FilterChain filterChain;

    public NettyHttpServerHandler() {
        super();
        this.filterChain = BeanContainer.getBean(FilterChain.class);
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, GatewayRequest msg) throws Exception {
        // 服务端 Span：提取上游 traceparent；挂载 OTel agent 时下游客户端埋点自动以本 Span 为父
        io.opentelemetry.api.trace.Span span = org.gateway.core.tracing.Tracing.startServerSpan(
                msg.getMethod().name(), msg.getPath(), msg.getHeaders(), msg.getRemoteAddress());
        io.opentelemetry.context.Scope scope = org.gateway.core.tracing.Tracing.makeCurrent(span);

        filterChain.execute(msg).whenComplete((response, ex) -> {
            scope.close();
            if (ex != null) {
                log.error("请求处理异常: {}", ex.getMessage(), ex);
                span.recordException(ex);
                response = GatewayResponseWriter.errorResponse(
                        HttpResponseStatus.INTERNAL_SERVER_ERROR,
                        "Internal Server Error: " + ex.getMessage());
            }
            if (response == null) {
                response = GatewayResponseWriter.errorResponse(
                        HttpResponseStatus.INTERNAL_SERVER_ERROR,
                        "Internal Server Error: No response generated");
            }
            String spanRouteId = response.getRouteId();
            if (spanRouteId == null) {
                spanRouteId = msg.getAttribute("routeId");
            }
            org.gateway.core.tracing.Tracing.endServerSpan(span, spanRouteId, response.getStatus());

            if (response.isStreaming() && response.getBodyStream() != null) {
                writeStreamingResponse(ctx, response);
            } else {
                ctx.channel().writeAndFlush(response);
            }
        });
    }

    /**
     * 流式响应写出：先写响应头（连接级流式，无 Content-Length），再逐块透传 BodyPart，
     * 结束写 LastHttpContent 并关闭连接（HTTP/1.1 依赖 close 划界，SSE 天然兼容）。
     */
    private void writeStreamingResponse(ChannelHandlerContext ctx, GatewayResponse response) {
        DefaultHttpResponse httpResponse = new DefaultHttpResponse(HttpVersion.HTTP_1_1,
                HttpResponseStatus.valueOf(response.getStatus()));

        if (response.getHeaders() != null) {
            for (Map.Entry<String, String> entry : response.getHeaders().entrySet()) {
                httpResponse.headers().set(entry.getKey(), entry.getValue());
            }
        }
        // 流式响应无定长，依赖连接关闭划界
        HttpUtil.setKeepAlive(httpResponse, false);
        httpResponse.headers().set("Connection", "close");

        // 空闲/超时检测会误杀长静默的 SSE 连接，流式期间移除
        removeIfPresent(ctx, "idle-handler");
        removeIfPresent(ctx, "read-timeout");
        removeIfPresent(ctx, "write-timeout");

        // 写出响应头并 flush，之后逐块写出
        ctx.writeAndFlush(httpResponse);

        response.getBodyStream().bind(
                // BodyPart → HttpContent 逐块写出
                chunk -> ctx.writeAndFlush(new DefaultHttpContent(io.netty.buffer.Unpooled.wrappedBuffer(chunk))),
                // 上游完成 → 末块 + 关闭连接
                () -> ctx.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT)
                        .addListener((Future<Void> f) -> ctx.close()),
                // 上游异常 → 直接关闭连接
                error -> {
                    log.warn("流式转发中断: {}", error.getMessage());
                    ctx.close();
                });
    }

    private void removeIfPresent(ChannelHandlerContext ctx, String name) {
        try {
            if (ctx.pipeline().get(name) != null) {
                ctx.pipeline().remove(name);
            }
        } catch (Exception ignored) {
            // 处理器可能已被移除
        }
    }
}
