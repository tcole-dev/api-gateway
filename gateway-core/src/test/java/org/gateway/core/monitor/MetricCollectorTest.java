package org.gateway.core.monitor;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.gateway.common.model.MetricData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MetricCollectorTest {

    private MetricCollector collector;

    @BeforeEach
    void setUp() {
        collector = new MetricCollector();
    }

    @Test
    void testEmptySnapshot() {
        MetricData data = collector.snapshot();
        assertEquals(0, data.getRequestCount());
        assertEquals(0, data.getErrorCount());
        assertEquals(0, data.getAvgQps());
        assertEquals(0, data.getRecentQps());
        assertEquals(0, data.getErrorRate());
        assertEquals(0, data.getP50());
        assertEquals(0, data.getP99());
        assertEquals(0, data.getMaxRt());
        assertNull(data.getRouteId());
    }

    @Test
    void testSingleRequest() {
        collector.record("route-1", 200, 50);

        MetricData data = collector.snapshot();
        assertEquals(1, data.getRequestCount());
        assertEquals(0, data.getErrorCount());
        assertEquals(0, data.getErrorRate());
        // 单请求落在 [32,64) 桶，桶上界估算 64 会被实测最大值截断为 50
        assertEquals(50, data.getP50());
        assertEquals(50, data.getP99());
        assertEquals(50, data.getMaxRt()); // 精确值
    }

    @Test
    void testErrorRequest() {
        collector.record("route-1", 200, 50);
        collector.record("route-1", 500, 100);
        collector.record("route-1", 404, 30);

        MetricData data = collector.snapshot();
        assertEquals(3, data.getRequestCount());
        assertEquals(2, data.getErrorCount());
        assertEquals(66.67, data.getErrorRate(), 0.01);
    }

    @Test
    void testAvgQpsAndRecentQps() {
        // 记录60个请求，使得avgQps=1 (60/60)，recentQps=12 (60/5)
        for (int i = 0; i < 60; i++) {
            collector.record("route-1", 200, 50);
        }

        MetricData data = collector.snapshot();
        assertTrue(data.getAvgQps() >= 1, "avgQps should be >= 1, got: " + data.getAvgQps());
        assertTrue(data.getRecentQps() >= 1, "recentQps should be >= 1, got: " + data.getRecentQps());
    }

    @Test
    void testPercentileWithHistogram() {
        // 100 个请求分布在 4 个桶
        // 10 个 → 0-1ms, 20 个 → 1-2ms, 30 个 → 2-4ms, 40 个 → 4-8ms
        for (int i = 0; i < 10; i++) collector.record("r", 200, 0);
        for (int i = 0; i < 20; i++) collector.record("r", 200, 1);
        for (int i = 0; i < 30; i++) collector.record("r", 200, 2);
        for (int i = 0; i < 40; i++) collector.record("r", 200, 4);

        MetricData data = collector.snapshot();
        assertEquals(100, data.getRequestCount());

        // P50: 目标=50, 累计 b0=10, b1=30, b2=60≥50
        // lower=2, upper=4, fraction=(50-30)/30=0.667 → 2+0.667*2=3
        assertEquals(3, data.getP50(), "P50 插值应为 3ms");

        // P99: 目标=99, 累计 b0=10,b1=30,b2=60,b3=100≥99
        // lower=4, upper=8, fraction=(99-60)/40=0.975 → 4+0.975*4=7
        // 估算值 7ms 超过实测最大值 4ms，按实测最大值截断
        assertEquals(4, data.getP99(), "P99 估算值不应超过实测最大 RT");

        assertEquals(4, data.getMaxRt()); // 记录的最大 RT 值
    }

    @Test
    void testPercentileBoundary() {
        collector.record("route-1", 200, 10); // 桶 [8,16)
        collector.record("route-1", 200, 20); // 桶 [16,32)

        MetricData data = collector.snapshot();
        assertEquals(2, data.getRequestCount());
        // P50: ceil(2*0.50)=1, 累计桶[8-16)=1≥1, lower=8 upper=16 fraction=1.0 → 16
        assertEquals(16, data.getP50());
        // P99: ceil(2*0.99)=2, 累计桶[8-16)=1<2, 桶[16-32)=2≥2, lower=16 upper=32 fraction=1.0 → 32
        // 估算值 32ms 超过实测最大值 20ms，按实测最大值截断
        assertEquals(20, data.getP99());
        assertEquals(20, data.getMaxRt()); // 精确值，不是桶上界 32
    }

    @Test
    void testActualMaxRt() {
        collector.record("route-1", 200, 150);
        collector.record("route-1", 200, 300);
        collector.record("route-1", 200, 50);

        MetricData data = collector.snapshot();
        assertEquals(300, data.getMaxRt(), "maxRt 应为精确最大值 300");
    }

    @Test
    void testSnapshotAndReset() {
        collector.record("route-1", 200, 50);
        collector.record("route-1", 500, 100);

        MetricData data1 = collector.snapshotAndReset();
        assertEquals(2, data1.getRequestCount());
        assertEquals(1, data1.getErrorCount());

        MetricData data2 = collector.snapshot();
        assertEquals(0, data2.getRequestCount());
    }

    @Test
    void testClear() {
        collector.record("route-1", 200, 50);
        collector.record("route-2", 200, 100);

        collector.clear();

        MetricData data = collector.snapshot();
        assertEquals(0, data.getRequestCount());
    }

    @Test
    void testConcurrentRecord() throws InterruptedException {
        int threadCount = 10;
        int recordsPerThread = 1000;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch latch = new CountDownLatch(threadCount);

        for (int t = 0; t < threadCount; t++) {
            executor.submit(() -> {
                try {
                    for (int i = 0; i < recordsPerThread; i++) {
                        collector.record("route-1", 200, 50);
                    }
                } finally {
                    latch.countDown();
                }
            });
        }

        latch.await();
        executor.shutdown();

        MetricData data = collector.snapshot();
        assertEquals(threadCount * recordsPerThread, data.getRequestCount());
    }

    @Test
    void testPerRouteSnapshot() {
        collector.record("route-user", 200, 10);
        collector.record("route-user", 200, 20);
        collector.record("route-order", 500, 30);

        MetricData userData = collector.snapshot("route-user");
        assertEquals("route-user", userData.getRouteId());
        assertEquals(2, userData.getRequestCount());
        assertEquals(0, userData.getErrorCount());

        MetricData orderData = collector.snapshot("route-order");
        assertEquals("route-order", orderData.getRouteId());
        assertEquals(1, orderData.getRequestCount());
        assertEquals(1, orderData.getErrorCount());
    }

    @Test
    void testRouteIsolation() {
        // 路由 A：200 条正常请求
        for (int i = 0; i < 200; i++) {
            collector.record("route-a", 200, 10);
        }
        // 路由 B：100 条错误请求
        for (int i = 0; i < 100; i++) {
            collector.record("route-b", 500, 50);
        }

        MetricData dataA = collector.snapshot("route-a");
        assertEquals(200, dataA.getRequestCount());
        assertEquals(0, dataA.getErrorCount());

        MetricData dataB = collector.snapshot("route-b");
        assertEquals(100, dataB.getRequestCount());
        assertEquals(100, dataB.getErrorCount());

        // 全局快照应汇总两路由
        MetricData global = collector.snapshot();
        assertEquals(300, global.getRequestCount());
        assertEquals(100, global.getErrorCount());
    }

    @Test
    void testRemoveRoute() {
        collector.record("route-x", 200, 10);
        collector.record("route-x", 200, 20);

        // 确认存在
        assertTrue(collector.getTrackedRoutes().contains("route-x"));
        MetricData before = collector.snapshot("route-x");
        assertEquals(2, before.getRequestCount());

        // 删除
        collector.removeRoute("route-x");
        assertFalse(collector.getTrackedRoutes().contains("route-x"));

        // 再次记录（重新创建该路由的统计）
        collector.record("route-x", 200, 30);
        MetricData after = collector.snapshot("route-x");
        assertEquals(1, after.getRequestCount());
        assertEquals(30, after.getMaxRt());
    }

    @Test
    void testSnapshotNonexistentRoute() {
        MetricData data = collector.snapshot("nonexistent");
        assertEquals("nonexistent", data.getRouteId());
        assertEquals(0, data.getRequestCount());
        assertTrue(data.getTimestamp() > 0);
    }

    @Test
    void testLargeRt() {
        collector.record("route-1", 200, 10000);

        MetricData data = collector.snapshot();
        assertEquals(1, data.getRequestCount());
        assertEquals(10000, data.getMaxRt(), "maxRt 应为精确值 10000，不是桶上界 8192");
    }

    @Test
    void testRecordDuringClear() throws InterruptedException {
        // 先写入一些数据
        for (int i = 0; i < 1000; i++) {
            collector.record("route-1", 200, 10);
        }

        // 并发：一个线程 clear，另一个线程持续 record
        CountDownLatch latch = new CountDownLatch(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        executor.submit(() -> {
            try {
                collector.clear();
            } finally {
                latch.countDown();
            }
        });

        executor.submit(() -> {
            try {
                for (int i = 0; i < 1000; i++) {
                    collector.record("route-1", 200, 10);
                }
            } finally {
                latch.countDown();
            }
        });

        latch.await();
        executor.shutdown();

        // clear 完成后不应崩溃，快照可正常获取
        MetricData data = collector.snapshot();
        assertNotNull(data);
    }

    @Test
    void testSnapshotAndResetPerRoute() {
        collector.record("route-z", 200, 10);
        collector.record("route-z", 500, 20);

        MetricData data1 = collector.snapshotAndReset("route-z");
        assertEquals("route-z", data1.getRouteId());
        assertEquals(2, data1.getRequestCount());
        assertEquals(1, data1.getErrorCount());

        MetricData data2 = collector.snapshot("route-z");
        assertEquals(0, data2.getRequestCount());
    }
}
