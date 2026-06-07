package org.gateway.common.utils;

import io.github.cdimascio.dotenv.Dotenv;
import io.github.cdimascio.dotenv.DotenvException;
import lombok.extern.slf4j.Slf4j;

/**
 * Dotenv 工具类（单例模式）
 * <p>
 * 优先级：系统环境变量 > .env 文件
 * <p>
 * 使用方式：DotenvUtil.get("KEY") 或 DotenvUtil.get("KEY", "defaultValue")
 */
@Slf4j
public class DotenvUtil {

    private static volatile Dotenv dotenv;

    private DotenvUtil() {
    }

    /**
     * 获取 Dotenv 单例
     * <p>
     * 双重检查锁（DCL）保证线程安全
     */
    private static Dotenv getDotenv() {
        if (dotenv == null) {
            synchronized (DotenvUtil.class) {
                if (dotenv == null) {
                    try {
                        dotenv = Dotenv.configure()
                                .ignoreIfMissing()  // .env 不存在时不报错
                                .load();
                        log.info(".env 文件加载成功");
                    } catch (DotenvException e) {
                        log.warn(".env 文件加载失败，将仅使用系统环境变量: {}", e.getMessage());
                        dotenv = Dotenv.configure()
                                .ignoreIfMissing()
                                .ignoreIfMalformed()
                                .load();
                    }
                }
            }
        }
        return dotenv;
    }

    /**
     * 获取配置值
     * <p>
     * 优先级：系统环境变量 > .env 文件
     *
     * @param key 配置键
     * @return 配置值，不存在时返回 null
     */
    public static String get(String key) {
        // 优先读取系统环境变量
        String value = System.getenv(key);
        if (value != null && !value.isBlank()) {
            return value;
        }
        // 回退到 .env 文件
        try {
            value = getDotenv().get(key);
        } catch (Exception e) {
            log.debug("从 .env 获取配置失败: {}", key);
        }
        return value;
    }

    /**
     * 获取配置值（带默认值）
     *
     * @param key          配置键
     * @param defaultValue 默认值
     * @return 配置值，不存在时返回默认值
     */
    public static String get(String key, String defaultValue) {
        String value = get(key);
        return value != null ? value : defaultValue;
    }

    /**
     * 获取 int 类型配置值
     *
     * @param key          配置键
     * @param defaultValue 默认值
     * @return 配置值
     */
    public static int getInt(String key, int defaultValue) {
        String value = get(key);
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            log.warn("配置值不是有效整数: {}={}", key, value);
            return defaultValue;
        }
    }

    /**
     * 获取 long 类型配置值
     *
     * @param key          配置键
     * @param defaultValue 默认值
     * @return 配置值
     */
    public static long getLong(String key, long defaultValue) {
        String value = get(key);
        if (value == null) {
            return defaultValue;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            log.warn("配置值不是有效长整数: {}={}", key, value);
            return defaultValue;
        }
    }
}
