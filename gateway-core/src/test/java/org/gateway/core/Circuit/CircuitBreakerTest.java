package org.gateway.core.Circuit;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.gateway.common.enums.CircuitStatusEnum;
import org.gateway.core.circuit.CircuitBreaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CircuitBreakerTest {

    private CircuitBreaker circuitBreaker;

    @BeforeEach
    void setUp() {
        // 50% 错误率阈值
        circuitBreaker = new CircuitBreaker(50);
    }

    // ==================== 基础状态 ====================

    @Test
    void testInitialState() {
        assertEquals(CircuitStatusEnum.CLOSED, circuitBreaker.getState());
        // allowRequest 返回 CircuitStatusEnum，不是 boolean
        assertEquals(CircuitStatusEnum.CLOSED, circuitBreaker.allowRequest());
        assertFalse(circuitBreaker.isOpen());
    }

    @Test
    void testClosedState_AllowAllRequests() {
        // CLOSED 状态应该允许所有请求，返回 CLOSED
        for (int i = 0; i < 100; i++) {
            assertEquals(CircuitStatusEnum.CLOSED, circuitBreaker.allowRequest());
        }
    }

    // ==================== 记录与错误率 ====================

    @Test
    void testRecordSuccess() {
        // 用 allowRequest 的返回值作为 admittedState，走真实调用链路
        CircuitStatusEnum admitted = circuitBreaker.allowRequest();
        assertEquals(CircuitStatusEnum.CLOSED, admitted);
        circuitBreaker.record(true, admitted);
        assertEquals(0.0, circuitBreaker.getErrorRate());
        assertEquals(CircuitStatusEnum.CLOSED, circuitBreaker.getState());
    }

    @Test
    void testRecordFailure() {
        CircuitStatusEnum admitted = circuitBreaker.allowRequest();
        circuitBreaker.record(false, admitted);
        assertEquals(100.0, circuitBreaker.getErrorRate());
    }

    @Test
    void testErrorRateCalculation() {
        // 10个请求，7成功3失败 = 30% 错误率
        CircuitStatusEnum[] admitted = new CircuitStatusEnum[10];
        for (int i = 0; i < 10; i++) {
            admitted[i] = circuitBreaker.allowRequest();
        }
        for (int i = 0; i < 7; i++) {
            circuitBreaker.record(true, admitted[i]);
        }
        for (int i = 7; i < 10; i++) {
            circuitBreaker.record(false, admitted[i]);
        }

        assertEquals(30.0, circuitBreaker.getErrorRate());
        assertEquals(CircuitStatusEnum.CLOSED, circuitBreaker.getState());
    }

    // ==================== 状态转换：CLOSED → OPEN ====================

    @Test
    void testClosedToOpen() {
        // 10个请求，5成功5失败，错误率50% >= 阈值50%
        for (int i = 0; i < 10; i++) {
            CircuitStatusEnum admitted = circuitBreaker.allowRequest();
            circuitBreaker.record(i < 5, admitted);  // 前5个成功，后5个失败
        }

        assertEquals(CircuitStatusEnum.OPEN, circuitBreaker.getState());
        assertTrue(circuitBreaker.isOpen());
    }

    @Test
    void testClosedToOpen_BelowThreshold() {
        // 10个请求，7成功3失败，错误率30% < 阈值50%，不应熔断
        for (int i = 0; i < 10; i++) {
            CircuitStatusEnum admitted = circuitBreaker.allowRequest();
            circuitBreaker.record(i < 7, admitted);
        }
        assertEquals(CircuitStatusEnum.CLOSED, circuitBreaker.getState());
    }

    @Test
    void testClosedToOpen_InsufficientRequests() {
        // 不足10个请求，即使100%错误也不触发熔断
        for (int i = 0; i < 9; i++) {
            CircuitStatusEnum admitted = circuitBreaker.allowRequest();
            circuitBreaker.record(false, admitted);
        }
        assertEquals(CircuitStatusEnum.CLOSED, circuitBreaker.getState());
    }

    // ==================== OPEN 状态 ====================

    @Test
    void testOpenState_RejectRequests() {
        forceOpen();
        assertEquals(CircuitStatusEnum.OPEN, circuitBreaker.getState());

        // OPEN 状态 allowRequest 返回 OPEN，拒绝请求
        assertEquals(CircuitStatusEnum.OPEN, circuitBreaker.allowRequest());
    }

    // ==================== OPEN → HALF_OPEN ====================

    @Test
    void testOpenToHalfOpen_AfterTimeout() throws InterruptedException {
        forceOpen();
        assertEquals(CircuitStatusEnum.OPEN, circuitBreaker.getState());

        // 等待冷却时间（10秒），验证状态转换
        Thread.sleep(10_500);

        // 冷却期后，allowRequest 应触发 OPEN → HALF_OPEN
        CircuitStatusEnum status = circuitBreaker.allowRequest();
        assertEquals(CircuitStatusEnum.HALF_OPEN, status);
        assertEquals(CircuitStatusEnum.HALF_OPEN, circuitBreaker.getState());
    }

    // ==================== HALF_OPEN 探测 ====================

    @Test
    void testHalfOpen_AllowLimitedProbes() throws InterruptedException {
        forceOpen();
        Thread.sleep(10_500);

        // 第1个请求触发 OPEN → HALF_OPEN，消耗1个探测槽
        assertEquals(CircuitStatusEnum.HALF_OPEN, circuitBreaker.allowRequest());
        // 第2、3个请求应该放行（共3个探测槽）
        assertEquals(CircuitStatusEnum.HALF_OPEN, circuitBreaker.allowRequest());
        assertEquals(CircuitStatusEnum.HALF_OPEN, circuitBreaker.allowRequest());
        // 第4个请求超过探测配额，应返回 OPEN
        assertEquals(CircuitStatusEnum.OPEN, circuitBreaker.allowRequest());
    }

    @Test
    void testHalfOpen_ProbeAllSuccess_RecoverToClosed() throws InterruptedException {
        forceOpen();
        Thread.sleep(10_500);

        // 3个探测请求全部成功 → 恢复 CLOSED
        for (int i = 0; i < 3; i++) {
            CircuitStatusEnum admitted = circuitBreaker.allowRequest();
            assertEquals(CircuitStatusEnum.HALF_OPEN, admitted);
            circuitBreaker.record(true, admitted);
        }
        assertEquals(CircuitStatusEnum.CLOSED, circuitBreaker.getState());
    }

    @Test
    void testHalfOpen_ProbeFails_BackToOpen() throws InterruptedException {
        forceOpen();
        Thread.sleep(10_500);

        // 第1个探测成功
        CircuitStatusEnum admitted1 = circuitBreaker.allowRequest();
        assertEquals(CircuitStatusEnum.HALF_OPEN, admitted1);
        circuitBreaker.record(true, admitted1);
        assertEquals(CircuitStatusEnum.HALF_OPEN, circuitBreaker.getState());

        // 第2个探测失败 → 立即回到 OPEN
        CircuitStatusEnum admitted2 = circuitBreaker.allowRequest();
        assertEquals(CircuitStatusEnum.HALF_OPEN, admitted2);
        circuitBreaker.record(false, admitted2);
        assertEquals(CircuitStatusEnum.OPEN, circuitBreaker.getState());
    }

    // ==================== 一致性校验 ====================

    @Test
    void testRecordWithMismatchedState_ShouldDiscard() {
        // CLOSED 状态下记录10个成功
        for (int i = 0; i < 10; i++) {
            circuitBreaker.record(true, CircuitStatusEnum.CLOSED);
        }
        double rateBefore = circuitBreaker.getErrorRate();

        // admittedState 是 HALF_OPEN，但当前是 CLOSED → 丢弃
        circuitBreaker.record(false, CircuitStatusEnum.HALF_OPEN);

        assertEquals(rateBefore, circuitBreaker.getErrorRate());
        assertEquals(CircuitStatusEnum.CLOSED, circuitBreaker.getState());
    }

    // ==================== 重置 ====================

    @Test
    void testReset() {
        forceOpen();
        assertEquals(CircuitStatusEnum.OPEN, circuitBreaker.getState());

        circuitBreaker.reset();

        assertEquals(CircuitStatusEnum.CLOSED, circuitBreaker.getState());
        assertEquals(0.0, circuitBreaker.getErrorRate());
        assertEquals(CircuitStatusEnum.CLOSED, circuitBreaker.allowRequest());
    }

    // ==================== 阈值边界 ====================

    @Test
    void testErrorThresholdClamp() {
        // -10 → 0：0% 阈值意味着任何错误都会触发熔断
        // 需要至少10个请求才能触发错误率检查
        CircuitBreaker cbNegative = new CircuitBreaker(-10);
        for (int i = 0; i < 10; i++) {
            CircuitStatusEnum admitted = cbNegative.allowRequest();
            cbNegative.record(false, admitted);
        }
        assertEquals(CircuitStatusEnum.OPEN, cbNegative.getState());

        // 150 → 100：100% 阈值，100%错误才触发
        CircuitBreaker cbOver = new CircuitBreaker(150);
        for (int i = 0; i < 10; i++) {
            cbOver.record(false, CircuitStatusEnum.CLOSED);
        }
        assertEquals(CircuitStatusEnum.OPEN, cbOver.getState());

        // 50 正常值
        CircuitBreaker cbNormal = new CircuitBreaker(50);
        assertEquals(CircuitStatusEnum.CLOSED, cbNormal.getState());
    }

    // ==================== 并发 ====================

    @Test
    void testConcurrentRecord() throws InterruptedException {
        int threadCount = 10;
        int recordsPerThread = 100;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch latch = new CountDownLatch(threadCount);

        for (int t = 0; t < threadCount; t++) {
            final boolean success = t % 2 == 0; // 偶数线程成功，奇数线程失败
            executor.submit(() -> {
                try {
                    for (int i = 0; i < recordsPerThread; i++) {
                        circuitBreaker.record(success, CircuitStatusEnum.CLOSED);
                    }
                } finally {
                    latch.countDown();
                }
            });
        }

        latch.await(10, TimeUnit.SECONDS);
        executor.shutdown();

        // 50% 成功率，应该触发熔断
        assertEquals(CircuitStatusEnum.OPEN, circuitBreaker.getState());
    }

    // ==================== 辅助方法 ====================

    /**
     * 强制触发熔断：记录足够多的失败请求使 CLOSED → OPEN
     */
    private void forceOpen() {
        for (int i = 0; i < 10; i++) {
            circuitBreaker.record(false, CircuitStatusEnum.CLOSED);
        }
    }
}
