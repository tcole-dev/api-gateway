package org.gateway.core.bean;

import org.gateway.common.config.GatewayConfig;
import org.gateway.common.enums.LoadBalanceStrategy;
import org.gateway.common.utils.DotenvUtil;
import org.gateway.common.utils.YamlUtil;
import org.gateway.core.balance.BalanceLoader;
import org.gateway.core.circuit.CircuitBreakerManager;
import org.gateway.core.client.RedissonComponent;
import org.gateway.core.discovery.DiscoveryManager;
import org.gateway.core.filter.FilterChain;
import org.gateway.core.filter.impl.AuthFilter;
import org.gateway.core.filter.impl.ErrorFilter;
import org.gateway.core.filter.impl.RateLimitFilter;
import org.gateway.core.monitor.MetricCollector;
import org.gateway.core.proxy.ProxyService;
import org.gateway.core.proxy.TrustedProxyResolver;
import org.gateway.core.router.RouteManager;
import java.util.HashMap;
import java.util.Map;

/**
 * 全局Bean容器：管理所有单例组件
 * 对外提供静态方法，内部使用单例
 */
public class BeanContainer {

    // 单例容器：存储所有组件实例
    private final Map<Class<?>, Object> beanMap = new HashMap<>();

    // 私有构造，禁止外部实例化
    private BeanContainer() {}

    // ========== 静态内部类单例 ==========
    private static class Holder {
        private static final BeanContainer INSTANCE = new BeanContainer();
    }

    // ========== 对外静态方法 ==========

    /**
     * 注册Bean
     * @param bean 组件实例，不能为空
     */
    public static void registerBean(Object bean) {
        if (bean == null) {
            throw new IllegalArgumentException("Bean cannot be null");
        }
        Holder.INSTANCE.beanMap.put(bean.getClass(), bean);
    }

    /**
     * 获取Bean
     * @param clazz 组件类，不能为空
     * @param <T> 组件类型
     */
    public static <T> T getBean(Class<T> clazz) {
        return (T) Holder.INSTANCE.beanMap.get(clazz);
    }

    /**
     * 清空容器（测试用）
     */
    public static void clear() {
        Holder.INSTANCE.beanMap.clear();
    }

    // ========== 内部初始化 ==========
    private void initBeans() {
        // 1. 加载全局配置（支持 ${ENV_VAR} 占位符，优先级：系统环境变量 > .env）
        GatewayConfig gatewayConfig = YamlUtil.loadAs("GatewayConfig.yaml", GatewayConfig.class);
        resolvePlaceholders(gatewayConfig);
        beanMap.put(GatewayConfig.class, gatewayConfig);

        // 2. 负载均衡器
        BalanceLoader balanceLoader = new BalanceLoader(LoadBalanceStrategy.WEIGHT_ROUND_ROBIN);
        beanMap.put(BalanceLoader.class, balanceLoader);

        // 3. 可信代理解析器
        TrustedProxyResolver trustedProxyResolver = new TrustedProxyResolver(gatewayConfig.getTrustedProxies());
        beanMap.put(TrustedProxyResolver.class, trustedProxyResolver);

        // 4. 注册 Redisson
        RedissonComponent redissonComponent = new RedissonComponent(gatewayConfig);
        beanMap.put(RedissonComponent.class, redissonComponent);

        // 5. 注册 RouteManager（依赖 Redisson）
        RouteManager routeManager = new RouteManager(redissonComponent);
        beanMap.put(RouteManager.class, routeManager);

        // 6. 注册 ProxyService（HttpClient 已在 BeanContainer.init() 之前由 main 注册）
        ProxyService proxyService = new ProxyService();
        beanMap.put(ProxyService.class, proxyService);

        // 7. 注册 MetricCollector
        MetricCollector metricCollector = new MetricCollector();
        beanMap.put(MetricCollector.class, metricCollector);

        // 8. 注册 CircuitBreakerManager
        CircuitBreakerManager circuitBreakerManager = new CircuitBreakerManager();
        beanMap.put(CircuitBreakerManager.class, circuitBreakerManager);

        // 9. 注册 FilterChain + ErrorFilter + RateLimitFilter + AuthFilter
        FilterChain filterChain = new FilterChain(routeManager, proxyService, circuitBreakerManager);
        filterChain.addFilter(new ErrorFilter());
        filterChain.addFilter(new RateLimitFilter(redissonComponent, gatewayConfig));
        filterChain.addFilter(new AuthFilter());
        beanMap.put(FilterChain.class, filterChain);

        // 10. 注册并启动服务发现（拉取 Nacos 实例快照，推送 RouteManager 热刷新）
        new DiscoveryManager(gatewayConfig.getNacos()).start();

        // 11. 所有组件就绪，初始化熔断器（RouteManager 构造时 CircuitBreakerManager 尚未注册）
        circuitBreakerManager.reconcile(routeManager.getRouteMap());
    }

    // ========== 对外初始化入口 ==========
    public static void init() {
        Holder.INSTANCE.initBeans();
    }

    /**
     * 解析 GatewayConfig 中的 ${KEY} 占位符
     * <p>
     * 支持的字段：nettyPort(仅 GATEWAY_PORT 覆盖), jwtSecret, redisAddress,
     * redisPassword, ssl.*, nacos.*
     * 优先级：系统环境变量 > .env 文件 > YAML 默认值
     */
    private void resolvePlaceholders(GatewayConfig config) {
        // 监听端口允许通过 GATEWAY_PORT 覆盖（容器编排/多实例联调时使用）
        config.setNettyPort(DotenvUtil.getInt("GATEWAY_PORT", config.getNettyPort()));
        config.setJwtSecret(resolveValue(config.getJwtSecret()));
        config.setRedisAddress(resolveValue(config.getRedisAddress()));
        if (config.getRedisPassword() != null) {
            config.setRedisPassword(resolveValue(config.getRedisPassword()));
        }

        if (config.getSsl() != null) {
            GatewayConfig.SslConfig ssl = config.getSsl();
            ssl.setKeyStorePath(resolveValue(ssl.getKeyStorePath()));
            ssl.setKeyStorePassword(resolveValue(ssl.getKeyStorePassword()));
        }

        if (config.getNacos() != null) {
            GatewayConfig.NacosConfig nacos = config.getNacos();
            // NACOS_DISCOVERY_ENABLED=true/false 可覆盖 yaml 中的启用开关
            String enabledEnv = DotenvUtil.get("NACOS_DISCOVERY_ENABLED");
            if (enabledEnv != null && !enabledEnv.isBlank()) {
                nacos.setEnabled(Boolean.parseBoolean(enabledEnv.trim()));
            }
            nacos.setServerAddr(resolveValue(nacos.getServerAddr()));
            nacos.setNamespace(resolveValue(nacos.getNamespace()));
            nacos.setGroup(resolveValue(nacos.getGroup()));
            nacos.setUsername(resolveValue(nacos.getUsername()));
            nacos.setPassword(resolveValue(nacos.getPassword()));
            nacos.setDefaultScheme(resolveValue(nacos.getDefaultScheme()));
        }
    }

    /**
     * 解析单个值：支持 ${KEY} 和 ${KEY:default} 格式
     * <p>
     * 优先级：系统环境变量 > .env 文件 > 默认值
     */
    private String resolveValue(String value) {
        if (value != null && value.startsWith("${") && value.endsWith("}")) {
            String inner = value.substring(2, value.length() - 1);
            String key;
            String defaultValue = null;

            // 支持 ${KEY:default} 语法
            int colonIndex = inner.indexOf(':');
            if (colonIndex >= 0) {
                key = inner.substring(0, colonIndex);
                defaultValue = inner.substring(colonIndex + 1);
            } else {
                key = inner;
            }

            String resolved = DotenvUtil.get(key);
            if (resolved != null) {
                return resolved;
            }
            if (defaultValue != null) {
                return defaultValue;
            }
            // 环境变量未设置且无默认值，返回 null 而非抛异常
            return null;
        }
        return value;
    }
}
