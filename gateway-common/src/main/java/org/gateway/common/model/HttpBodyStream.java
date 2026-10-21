package org.gateway.common.model;

import java.util.function.Consumer;

/**
 * HTTP 响应体流（上游 SSE / chunked 流式响应的透传载体）
 * <p>
 * HttpClient 从上游收到 BodyPart 时调用 {@link #onPart}；
 * 网关侧（Netty Handler）先返回响应头，再通过 {@link #bind} 绑定写出回调，
 * 后续数据逐块透传到客户端，不整包缓冲。
 */
public class HttpBodyStream {

    private volatile Consumer<byte[]> sink;

    private volatile Runnable completeHandler;

    private volatile Consumer<Throwable> errorHandler;

    /**
     * 绑定写出回调（由 Netty 侧在写出门调约前调用）
     */
    public void bind(Consumer<byte[]> sink, Runnable complete, Consumer<Throwable> error) {
        this.sink = sink;
        this.completeHandler = complete;
        this.errorHandler = error;
    }

    /**
     * 上游 BodyPart 到达（单线程回调，顺序到达）
     */
    public void onPart(byte[] chunk) {
        Consumer<byte[]> current = sink;
        if (current != null) {
            current.accept(chunk);
        }
    }

    /**
     * 上游数据发送完成（error=null）或失败
     */
    public void finish(Throwable error) {
        if (error == null) {
            Runnable complete = completeHandler;
            if (complete != null) {
                complete.run();
            }
        } else {
            Consumer<Throwable> errorHandler = this.errorHandler;
            if (errorHandler != null) {
                errorHandler.accept(error);
            }
        }
    }
}
