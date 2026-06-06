package org.gateway.admin.dto;

import lombok.Data;

/**
 * 发布状态视图
 */
@Data
public class PublishStatusVO {

    /** 已发布路由数 */
    private long publishedCount;

    /** 最后发布时间 */
    private String lastPublishTime;

    /** Redis连接状态 */
    private boolean redisConnected;
}
