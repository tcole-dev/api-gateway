-- Gateway Admin 数据库初始化脚本
-- 数据库: gateway_admin
-- 字符集: utf8mb4

CREATE DATABASE IF NOT EXISTS `gateway_admin` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE `gateway_admin`;

-- 管理员用户表
DROP TABLE IF EXISTS `admin_user`;
CREATE TABLE `admin_user` (
    `id`            BIGINT          NOT NULL AUTO_INCREMENT  COMMENT '主键ID',
    `username`      VARCHAR(32)     NOT NULL                 COMMENT '用户名',
    `password`      VARCHAR(128)    NOT NULL                 COMMENT '密码(BCrypt)',
    `create_time`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='管理员用户表';


-- 路由定义表
DROP TABLE IF EXISTS `gateway_route`;
CREATE TABLE `gateway_route` (
    `id`                    BIGINT          NOT NULL AUTO_INCREMENT  COMMENT '主键ID',
    `route_id`              VARCHAR(64)     NOT NULL                 COMMENT '路由唯一标识，如 user-service',
    `path`                  VARCHAR(255)    NOT NULL                 COMMENT '匹配路径，如 /api/user/**',
    `enabled`               TINYINT(1)      NOT NULL DEFAULT 1       COMMENT '是否启用：0-禁用 1-启用',
    `sort_order`            INT             NOT NULL DEFAULT 0       COMMENT '匹配优先级，数值越大越优先',
    `limit_rate`            INT             NOT NULL DEFAULT 0       COMMENT '限流阈值(每秒请求数)，0表示不限流',
    `auth_paths`            VARCHAR(512)    DEFAULT NULL             COMMENT '认证路径列表(JSON数组)，null不认证，["*"]全认证',
    `circuit_breaker_limit` INT             NOT NULL DEFAULT 50      COMMENT '熔断阈值(错误率百分比)',
    `description`           VARCHAR(255)    DEFAULT NULL             COMMENT '路由描述',
    `create_time`           DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time`           DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_route_id` (`route_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='网关路由定义表';

-- 服务实例表
DROP TABLE IF EXISTS `gateway_service_instance`;
CREATE TABLE `gateway_service_instance` (
    `id`            BIGINT          NOT NULL AUTO_INCREMENT  COMMENT '主键ID',
    `route_id`      VARCHAR(64)     NOT NULL                 COMMENT '所属路由ID',
    `instance_id`   VARCHAR(64)     NOT NULL                 COMMENT '实例唯一标识',
    `host`          VARCHAR(128)    NOT NULL                 COMMENT '主机地址',
    `port`          INT             NOT NULL                 COMMENT '端口号',
    `weight`        INT             NOT NULL DEFAULT 100     COMMENT '权重，数值越大优先选中',
    `healthy`       TINYINT(1)      NOT NULL DEFAULT 1       COMMENT '健康状态：0-不健康 1-健康',
    `scheme`        VARCHAR(8)      NOT NULL DEFAULT 'http'  COMMENT '协议：http/https',
    `create_time`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_instance_id` (`instance_id`),
    KEY `idx_route_id` (`route_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='网关服务实例表';

-- 初始化示例数据
-- 默认管理员账号 admin / admin123 (BCrypt加密)
INSERT INTO `admin_user` (`username`, `password`)
VALUES ('admin', '$10$Rn5jr5gwWXW9B75m7SEi7e0iIqPXS1DQ1Hib4fbEN5vjta7d7bJsG');

INSERT INTO `gateway_route` (`route_id`, `path`, `enabled`, `sort_order`, `limit_rate`, `auth_paths`, `circuit_breaker_limit`, `description`)
VALUES
    ('user-service',  '/api/user/**',  1, 10, 100, NULL,          50, '用户服务路由'),
    ('order-service', '/api/order/**', 1, 20, 80,  NULL,          60, '订单服务路由');

INSERT INTO `gateway_service_instance` (`route_id`, `instance_id`, `host`, `port`, `weight`, `healthy`, `scheme`)
VALUES
    ('user-service',  'user-1',  '127.0.0.1', 8081, 100, 1, 'http'),
    ('user-service',  'user-2',  '127.0.0.1', 8082, 80,  1, 'http'),
    ('order-service', 'order-1', '127.0.0.1', 9001, 100, 1, 'http');
