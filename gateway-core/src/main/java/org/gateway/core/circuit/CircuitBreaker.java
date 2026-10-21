package org.gateway.core.circuit;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;

import org.gateway.common.enums.CircuitStatusEnum;

import lombok.extern.slf4j.Slf4j;

/**
 * 熔断器实现：滑动窗口 + 状态机
 *
 * 三种状态：
 * - CLOSED：正常状态，所有请求放行，统计错误率
 * - OPEN：熔断状态，拒绝所有请求，等待冷却时间
 * - HALF_OPEN：半开状态，允许少量探测请求
 *
 * 状态转换：
 * - CLOSED → OPEN：错误率超过阈值
 * - OPEN → HALF_OPEN：等待冷却时间（10秒）
 * - HALF_OPEN → CLOSED：探测请求全部成功
 * - HALF_OPEN → OPEN：探测请求有失败
 */
@Slf4j
public class CircuitBreaker {

    // 熔断器状态
    private final AtomicReference<CircuitStatusEnum> state = new AtomicReference<>(CircuitStatusEnum.CLOSED);

    // 错误率阈值（百分比），达到即进入OPEN状态
    private volatile int errorThreshold;

    // 窗口大小，默认为10秒
    private static final int WINDOW_SIZE = 10;

    // 半开状态允许通过的探测请求数
    private static final int HALF_OPEN_MAX_REQUESTS = 3;

    // 从OPEN到HALF_OPEN的等待时间（毫秒）
    private static final long OPEN_TIMEOUT_MS = 10_000;

    // 滑动窗口：每秒的请求数
    private final AtomicLongArray reqArray = new AtomicLongArray(WINDOW_SIZE);

    // 滑动窗口：每秒的错误数
    private final AtomicLongArray errArray = new AtomicLongArray(WINDOW_SIZE);

    // 滑动窗口：时间戳（用于判断槽位是否过期）
    private final AtomicLongArray tsArray = new AtomicLongArray(WINDOW_SIZE);

    // 半开状态：允许通过的探测请求数
    private final AtomicInteger halfOpenRequests = new AtomicInteger();

    // 半开状态：成功的探测请求数
    private final AtomicInteger halfOpenSuccess = new AtomicInteger();

    // 进入OPEN状态的时间，用于计算等待时间
    private volatile long openTimeStamp;

    /**
     * 构造函数
     *
     * @param errorThreshold 错误率阈值（百分比，0-100）
     */
    public CircuitBreaker(int errorThreshold) {
        this.errorThreshold = Math.max(0, Math.min(100, errorThreshold));
    }

    /**
     * 判断是否允许请求通过
     *
     * @return 熔断器状态
     */
    public CircuitStatusEnum allowRequest() {
        CircuitStatusEnum status = state.get();
        return switch (status) {
            case CLOSED -> CircuitStatusEnum.CLOSED;

            case OPEN -> {
                if (System.currentTimeMillis() - openTimeStamp >= OPEN_TIMEOUT_MS) {
                    if (state.compareAndSet(CircuitStatusEnum.OPEN, CircuitStatusEnum.HALF_OPEN)) {
                        halfOpenRequests.set(1);  // 触发转换的请求计入探测配额
                        halfOpenSuccess.set(0);
                        log.info("[CircuitBreaker] OPEN -> HALF_OPEN，开始探测");
                        yield CircuitStatusEnum.HALF_OPEN;
                    }
                }
                yield CircuitStatusEnum.OPEN;
            }

            case HALF_OPEN -> {
                yield halfOpenAllow() ? CircuitStatusEnum.HALF_OPEN : CircuitStatusEnum.OPEN;
            }
        };
    }

    /**
     * 判断半开状态是否允许请求通过
     *
     * @return 是否允许通过

     */
    private boolean halfOpenAllow() {
        int cnt = halfOpenRequests.getAndUpdate(v -> {
            if (v < HALF_OPEN_MAX_REQUESTS) {
                return v + 1;
            } else {
                return v; // 超过配额，不再增加
            }
        });
        return cnt < HALF_OPEN_MAX_REQUESTS;
    }

    /**
     * 记录请求结果
     *
     * @param success       请求是否成功
     * @param admittedState 请求放行时的熔断器状态
     */
    public void record(boolean success, CircuitStatusEnum admittedState) {
        // 状态不一致 → 丢弃，不计入统计
        // 该响应属于"上一个时代的遗民"，对当前状态无参考价值
        if (admittedState != state.get()) {
            return;
        }

        long nowSec = System.currentTimeMillis() / 1000;
        int idx = (int) (nowSec % WINDOW_SIZE);

        // 时间槽变化：清零该槽位的数据
        if (tsArray.get(idx) != nowSec) {
            reqArray.set(idx, 0);
            errArray.set(idx, 0);
            tsArray.set(idx, nowSec);
        }

        // 累加请求数和错误数
        reqArray.incrementAndGet(idx);
        if (!success) {
            errArray.incrementAndGet(idx);
        }

        // 根据当前状态处理
        CircuitStatusEnum currentState = state.get();
        switch (currentState) {
            case CLOSED -> checkErrorRate();
            case HALF_OPEN -> handleHalfOpen(success);
            case OPEN -> {} // 一致性校验已保证不会进入此处
        }
    }

    /**
     * 检查错误率，判断是否需要熔断
     * 遍历滑动窗口，统计有效槽位的请求数和错误数
     */
    private void checkErrorRate() {
        long nowSec = System.currentTimeMillis() / 1000;
        long totalReq = 0;
        long totalErr = 0;

        for (int i = 0; i < WINDOW_SIZE; i++) {
            long ts = tsArray.get(i);
            // 判断槽位是否在窗口内
            if (ts > 0 && nowSec - ts < WINDOW_SIZE && ts <= nowSec) {
                totalReq += reqArray.get(i);
                totalErr += errArray.get(i);
            }
        }

        // 请求数不足，不判断
        if (totalReq < 10) {
            return;
        }

        // 计算错误率
        double errorRate = (double) totalErr / totalReq * 100;

        // 超过阈值，触发熔断
        if (errorRate >= errorThreshold) {
            if (state.compareAndSet(CircuitStatusEnum.CLOSED, CircuitStatusEnum.OPEN)) {
                openTimeStamp = System.currentTimeMillis();
                log.warn("[CircuitBreaker] CLOSED -> OPEN，错误率: {}%, 阈值: {}%",
                        String.format("%.1f", errorRate), errorThreshold);
            }
        }
    }

    /**
     * 处理半开状态的探测结果
     *
     * @param success 探测是否成功
     */
    private void handleHalfOpen(boolean success) {
        if (success) {
            // 探测成功，增加成功计数
            int successCount = halfOpenSuccess.incrementAndGet();

            // 检查是否所有探测都成功
            if (successCount >= HALF_OPEN_MAX_REQUESTS) {
                if (state.compareAndSet(CircuitStatusEnum.HALF_OPEN, CircuitStatusEnum.CLOSED)) {
                    resetCounters();
                    log.info("[CircuitBreaker] HALF_OPEN -> CLOSED，探测成功，恢复正常");
                }
            }
        } else {
            // 探测失败，重新熔断
            if (state.compareAndSet(CircuitStatusEnum.HALF_OPEN, CircuitStatusEnum.OPEN)) {
                openTimeStamp = System.currentTimeMillis();
                log.warn("[CircuitBreaker] HALF_OPEN -> OPEN，探测失败，重新熔断");
            }
        }
    }

    /**
     * 重置计数器
     */
    private void resetCounters() {
        halfOpenRequests.set(0);
        halfOpenSuccess.set(0);
        for (int i = 0; i < WINDOW_SIZE; i++) {
            reqArray.set(i, 0);
            errArray.set(i, 0);
            tsArray.set(i, 0);
        }
    }

    /**
     * 获取当前状态
     *
     * @return 熔断器状态
     */
    public CircuitStatusEnum getState() {
        return state.get();
    }

    /**
     * 获取当前错误率
     *
     * @return 错误率（百分比）
     */
    public double getErrorRate() {
        long nowSec = System.currentTimeMillis() / 1000;
        long totalReq = 0;
        long totalErr = 0;

        for (int i = 0; i < WINDOW_SIZE; i++) {
            long ts = tsArray.get(i);
            if (ts > 0 && nowSec - ts < WINDOW_SIZE && ts <= nowSec) {
                totalReq += reqArray.get(i);
                totalErr += errArray.get(i);
            }
        }

        if (totalReq == 0) {
            return 0;
        }
        return (double) totalErr / totalReq * 100;
    }

    /**
     * 手动重置熔断器
     */
    public void reset() {
        state.set(CircuitStatusEnum.CLOSED);
        resetCounters();
        log.info("[CircuitBreaker] 手动重置，状态: CLOSED");
    }

    /**
     * 是否处于熔断状态
     *
     * @return true 熔断中，false 正常
     */
    public boolean isOpen() {
        return state.get() == CircuitStatusEnum.OPEN;
    }

    
    public void setErrorThreshold(int errorThreshold) {
        this.errorThreshold = errorThreshold;
    }
}
