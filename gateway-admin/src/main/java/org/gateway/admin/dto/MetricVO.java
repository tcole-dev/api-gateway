package org.gateway.admin.dto;

import lombok.Data;

import java.util.List;

/**
 * 监控指标视图
 */
@Data
public class MetricVO {

    private MetricItem global;
    private List<MetricItem> routes;

    @Data
    public static class MetricItem {
        private String routeId;
        private long requestCount;
        private long errorCount;
        private int avgQps;
        private int recentQps;
        private double errorRate;
        private long p50;
        private long p99;
        private long maxRt;
        private long timestamp;
    }
}
