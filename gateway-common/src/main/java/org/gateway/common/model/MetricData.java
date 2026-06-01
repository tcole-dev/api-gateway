package org.gateway.common.model;

import lombok.Data;

/**
 * 监控指标快照数据
 * 由 MetricCollector.snapshot() 生成，用于日志输出和 API 返回
 */
@Data
public class MetricData {

    /** 路由ID，null 表示全局汇总 */
    private String routeId;

    /** 窗口内请求数 */
    private long requestCount;

    /** 窗口内错误数（status >= 400） */
    private long errorCount;

    /** 60 秒窗口平均 QPS */
    private int avgQps;

    /** 最近 5 秒窗口 QPS，对流量突变更敏感 */
    private int recentQps;

    /** 错误率（百分比） */
    private double errorRate;

    /** 中位响应时间 ms */
    private long p50;

    /** 99分位响应时间 ms */
    private long p99;

    /** 最大响应时间 ms */
    private long maxRt;

    /** 快照时间戳 */
    private long timestamp;
}
