package org.gateway.core.tracing;

import java.util.Map;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;

import lombok.extern.slf4j.Slf4j;

/**
 * 链路追踪助手（OpenTelemetry API 埋点）
 * <p>
 * 运行时两种形态：
 * - 未挂载 OTel javaagent：GlobalOpenTelemetry 为 no-op 实现，本类开销趋近于零
 * - 挂载 agent（配 OTEL_* 环境变量）：服务端 Span 由本类创建，
 *   上下文自动与 agent 对上游 HTTP 客户端的埋点衔接，全链路经 OTLP 上报
 * <p>
 * 传播协议：W3C Trace Context（traceparent/tracestate）
 */
@Slf4j
public final class Tracing {

    private static final Tracer TRACER = GlobalOpenTelemetry.get()
            .getTracer("org.gateway.core", "1.0.0");

    /** 从请求头提取 traceparent 的载体适配 */
    private static final TextMapGetter<Map<String, String>> HEADER_GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier == null ? java.util.List.<String>of() : (java.util.Set<String>) carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            if (carrier == null || key == null) {
                return null;
            }
            return carrier.get(key);
        }
    };

    private Tracing() {
    }

    /**
     * 为进入网关的请求创建服务端 Span（提取上游 traceparent 作为父上下文）
     *
     * @param method  HTTP 方法
     * @param path    请求路径
     * @param headers 请求头（含 traceparent 时链接上游链路）
     * @param remoteAddr 客户端地址（可选）
     */
    public static Span startServerSpan(String method, String path, Map<String, String> headers, String remoteAddr) {
        try {
            Context parent = GlobalOpenTelemetry.get().getPropagators()
                    .getTextMapPropagator()
                    .extract(Context.current(), headers, HEADER_GETTER);

            Span span = TRACER.spanBuilder("HTTP " + (method == null ? "GET" : method))
                    .setSpanKind(SpanKind.SERVER)
                    .setParent(parent)
                    .setAttribute("http.request.method", method == null ? "GET" : method)
                    .setAttribute("url.path", path == null ? "" : path)
                    .setAttribute("network.peer.address", remoteAddr == null ? "" : remoteAddr)
                    .startSpan();
            return span;
        } catch (Throwable t) {
            // 埋点失败不影响转发
            log.debug("创建 Span 失败: {}", t.getMessage());
            return Span.getInvalid();
        }
    }

    /**
     * 在 Span 上下文中执行（保证同步转发路径上 agent 对客户端的埋点以本 Span 为父）
     */
    public static Scope makeCurrent(Span span) {
        try {
            return span.makeCurrent();
        } catch (Throwable t) {
            return Scope.noop(); // no-op 兜底
        }
    }

    /**
     * 结束服务端 Span，记录状态码与匹配到的路由
     */
    public static void endServerSpan(Span span, String routeId, Integer status) {
        try {
            if (span == null || !span.isRecording()) {
                return;
            }
            if (routeId != null) {
                span.setAttribute("gateway.route", routeId);
            }
            if (status != null) {
                span.setAttribute("http.response.status_code", status);
            }
            span.end();
        } catch (Throwable t) {
            log.debug("结束 Span 失败: {}", t.getMessage());
        }
    }
}
