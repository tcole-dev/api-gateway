package org.gateway.core.handler;

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.*;
import io.netty.util.CharsetUtil;
import lombok.extern.slf4j.Slf4j;
import org.gateway.common.model.GatewayRequest;

/**
 * 健康检查处理器
 * <p>
 * 拦截 /health 请求，直接返回 {"status":"UP"}，不走 FilterChain
 * 支持 GET /health 和 GET /health/
 */
@Slf4j
public class HealthCheckHandler extends SimpleChannelInboundHandler<GatewayRequest> {

    private static final String HEALTH_PATH = "/health";

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, GatewayRequest request) throws Exception {
        String path = request.getPath();

        // 非健康检查请求，传递给下一个 Handler
        if (!HEALTH_PATH.equals(path) && !"/health/".equals(path)) {
            ctx.fireChannelRead(request);
            return;
        }

        // 构造健康检查响应
        String body = "{\"status\":\"UP\"}";
        FullHttpResponse response = new DefaultFullHttpResponse(
                HttpVersion.HTTP_1_1,
                HttpResponseStatus.OK,
                Unpooled.copiedBuffer(body, CharsetUtil.UTF_8)
        );
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, "application/json; charset=UTF-8");
        response.headers().set(HttpHeaderNames.CONTENT_LENGTH, response.content().readableBytes());
        response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.KEEP_ALIVE);

        log.debug("健康检查请求: {}", request.getRequestId());
        ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
    }
}
