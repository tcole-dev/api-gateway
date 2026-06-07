package org.gateway.core.monitor;

import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import org.gateway.common.model.MetricData;

/**
 * 路由统计：滑动窗口(60s) + 滑动直方图(15桶) + 精确最大值
 *
 * 数据结构：
 * - 每秒一个槽位，存储请求数、错误数、RT直方图、最大RT
 * - 写入时：时间槽变化则清零，确保数据不过期
 * - 读取时：遍历有效槽位，累加计算指标
 *
 * 线程安全：record()用读锁(tryLock)，clear/snapshot用写锁
 */
public class RouteStats {
    static final int WINDOW = 60;           // 滑动窗口(秒)
    static final int RECENT = 5;            // 近期窗口(秒)
    static final long[] RT_BOUNDS = {1, 2, 4, 8, 16, 32, 64, 128, 256, 512, 1024, 2048, 4096, 8192};
    static final int RT_BUCKETS = RT_BOUNDS.length + 1; // 15个桶，最后一个为[8192,∞)

    // 滑动窗口：每秒的请求数、错误数、时间戳
    final AtomicLongArray reqs = new AtomicLongArray(WINDOW);
    final AtomicLongArray errs = new AtomicLongArray(WINDOW);
    final AtomicLongArray ts = new AtomicLongArray(WINDOW);

    // 滑动直方图：每秒一个直方图，写入时直接覆盖
    final AtomicLongArray[] rtHistPerSlot = new AtomicLongArray[WINDOW];

    // 每秒的最大RT
    final AtomicLongArray maxRtPerSlot = new AtomicLongArray(WINDOW);

    // 最后活动时间(毫秒)，用于内存清理和快照数据可用性判断
    final AtomicLong lastActiveMs = new AtomicLong(System.currentTimeMillis());

    // 读写锁：record用读锁(tryLock)，clear/snapshot用写锁
    final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    public RouteStats() {
        for (int i = 0; i < WINDOW; i++) {
            rtHistPerSlot[i] = new AtomicLongArray(RT_BUCKETS);
        }
    }

    /**
     * 记录单次请求
     * 滑动窗口：时间槽变化时清零，确保数据不过期
     */
    public void record(int status, long rt) {
        if (!lock.readLock().tryLock()) return; // clear进行中，跳过
        try {
            long nowMs = System.currentTimeMillis();
            lastActiveMs.set(nowMs);

            long nowSec = nowMs / 1000;
            int idx = (int) (nowSec % WINDOW);

            // 时间槽变化：清零该槽位的所有数据
            if (ts.get(idx) != nowSec) {
                reqs.set(idx, 0);
                errs.set(idx, 0);
                maxRtPerSlot.set(idx, 0);
                for (int i = 0; i < RT_BUCKETS; i++) {
                    rtHistPerSlot[idx].set(i, 0);
                }
                ts.set(idx, nowSec);
            }

            reqs.incrementAndGet(idx);
            if (status >= 400) errs.incrementAndGet(idx);

            // RT直方图：二分查找桶索引
            int lo = 0, hi = RT_BOUNDS.length - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (RT_BOUNDS[mid] <= rt) lo = mid + 1;
                else hi = mid - 1;
            }
            rtHistPerSlot[idx].incrementAndGet(lo);

            // 更新该秒的最大RT
            long cur;
            do { cur = maxRtPerSlot.get(idx); } while (rt > cur && !maxRtPerSlot.compareAndSet(idx, cur, rt));
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * 构建快照
     * @param reset 是否重置
     * @param routeId 路由ID(null=全局)
     */
    public MetricData buildSnapshot(boolean reset, String routeId) {
        long nowSec = System.currentTimeMillis() / 1000;
        long totalReq = 0, totalErr = 0, recentReq = 0;
        long maxRt = 0;

        // 合并所有有效槽位的直方图
        long[] mergedRt = new long[RT_BUCKETS];

        for (int i = 0; i < WINDOW; i++) {
            long slotTs = ts.get(i);
            // 判断槽位是否在60秒窗口内
            if (slotTs > 0 && nowSec - slotTs < WINDOW && slotTs <= nowSec) {
                totalReq += reqs.get(i);
                totalErr += errs.get(i);
                if (nowSec - slotTs < RECENT) recentReq += reqs.get(i);

                // 累加直方图
                for (int j = 0; j < RT_BUCKETS; j++) {
                    mergedRt[j] += rtHistPerSlot[i].get(j);
                }

                // 更新最大RT
                long slotMaxRt = maxRtPerSlot.get(i);
                if (slotMaxRt > maxRt) maxRt = slotMaxRt;
            }
        }

        // 重置
        if (reset) {
            for (int i = 0; i < WINDOW; i++) {
                reqs.set(i, 0);
                errs.set(i, 0);
                ts.set(i, 0);
                maxRtPerSlot.set(i, 0);
                for (int j = 0; j < RT_BUCKETS; j++) {
                    rtHistPerSlot[i].set(j, 0);
                }
            }
            lastActiveMs.set(System.currentTimeMillis());
        }

        // 计算指标
        return compute(totalReq, totalErr, recentReq, mergedRt, maxRt, routeId);
    }

    /**
     * 计算MetricData
     */
    static MetricData compute(long totalReq, long totalErr, long recentReq, long[] rt, long maxRt, String routeId) {
        // 直方图总请求数
        long histTotal = 0;
        for (int i = 0; i < RT_BUCKETS; i++) histTotal += rt[i];

        MetricData data = new MetricData();
        data.setRouteId(routeId);
        data.setRequestCount(totalReq);
        data.setErrorCount(totalErr);
        data.setAvgQps((int) Math.round((double) totalReq / WINDOW));
        data.setRecentQps((int) Math.round((double) recentReq / RECENT));
        data.setErrorRate(totalReq > 0 ? (double) totalErr / totalReq * 100 : 0);
        data.setMaxRt(maxRt);

        if (histTotal > 0) {
            data.setP50(Math.min(percentile(rt, histTotal, 0.50), maxRt));
            data.setP99(Math.min(percentile(rt, histTotal, 0.99), maxRt));
        }
        data.setTimestamp(System.currentTimeMillis());
        return data;
    }

    /**
     * 桶内线性插值计算分位数
     */
    static long percentile(long[] rt, long total, double p) {
        long target = (long) Math.ceil(total * p);
        long cum = 0;
        for (int i = 0; i < RT_BUCKETS; i++) {
            if (rt[i] == 0) continue;
            long before = cum;
            cum += rt[i];
            if (cum >= target) {
                long lower = (i == 0) ? 0 : RT_BOUNDS[i - 1];
                long upper = (i < RT_BOUNDS.length) ? RT_BOUNDS[i] : Long.MAX_VALUE;
                return lower + (long) (((target - before) / (double) rt[i]) * (upper - lower));
            }
        }
        return RT_BOUNDS[RT_BOUNDS.length - 1];
    }

    /**
     * 清空所有数据
     */
    public void clear() {
        lock.writeLock().lock();
        try {
            for (int i = 0; i < WINDOW; i++) {
                reqs.set(i, 0);
                errs.set(i, 0);
                ts.set(i, 0);
                maxRtPerSlot.set(i, 0);
                for (int j = 0; j < RT_BUCKETS; j++) {
                    rtHistPerSlot[i].set(j, 0);
                }
            }
            lastActiveMs.set(System.currentTimeMillis());
        } finally {
            lock.writeLock().unlock();
        }
    }
}
