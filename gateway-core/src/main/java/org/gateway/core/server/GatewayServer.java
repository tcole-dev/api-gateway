package org.gateway.core.server;


import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.KeyStore;

import javax.net.ssl.KeyManagerFactory;

import org.gateway.common.config.GatewayConfig;
import org.gateway.core.bean.BeanContainer;
import org.gateway.core.client.HttpClient;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class GatewayServer {

    private final int port;
    private final EventLoopGroup workerGroup;
    private final SslContext sslContext;

    public GatewayServer(int port, EventLoopGroup workerGroup, SslContext sslContext) {
        this.port = port;
        this.workerGroup = workerGroup;
        this.sslContext = sslContext;
    }

    public void run () {
        EventLoopGroup bossGroup = new NioEventLoopGroup(1);

        try {
            ServerBootstrap bootstrap = new ServerBootstrap();
            bootstrap.group(bossGroup, workerGroup)
                    // Channel类型
                    .channel(NioServerSocketChannel.class)
                    // 连接队列大小
                    .option(ChannelOption.SO_BACKLOG, 128)
                    // 保持长连接
                    .childOption(ChannelOption.SO_KEEPALIVE, true)
                    .childHandler(new GatewayInitializer(sslContext));
            // 启动
            ChannelFuture future = bootstrap.bind(port).sync();

            log.info("==============================================");
            log.info("网关开启在端口： {}", port);
            log.info("==============================================");

            // 阻塞监听，直到关闭
            future.channel().closeFuture().sync();

        } catch (InterruptedException e) {
            log.error("网关服务器启动失败 {}", e.getMessage());
            Thread.currentThread().interrupt();

        } finally {
            log.info("==============================================");
            log.info("网关服务器关闭");
            log.info("==============================================");
            // 优雅关闭
            try {
                HttpClient.closeClient(); // 优雅关闭 HttpClient
                var discoveryManager = BeanContainer.getBean(org.gateway.core.discovery.DiscoveryManager.class);
                if (discoveryManager != null) {
                    discoveryManager.stop(); // 停止 Nacos 服务发现轮询
                }

                bossGroup.shutdownGracefully().sync();
                workerGroup.shutdownGracefully().sync();
            } catch (InterruptedException e) {
                log.error("网关服务器关闭失败 {}", e.getMessage());
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 从 PKCS12 证书文件构建 SSL 上下文
     *
     * @param keyStorePath     证书文件绝对路径
     * @param keyStorePassword 证书密码
     * @return SslContext 实例
     * @throws Exception 证书文件不存在或加载失败
     */
    private static SslContext buildSslContext(String keyStorePath, String keyStorePassword) throws Exception {
        File file = new File(keyStorePath);
        if (!file.isAbsolute()) {
            throw new IllegalStateException("SSL 证书路径为绝对路径: " + keyStorePath);
        }
        if (!file.exists()) {
            throw new IllegalStateException("SSL 证书文件不存在: " + keyStorePath);
        }

        try (InputStream is = new FileInputStream(file)) {
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            char[] password = keyStorePassword != null ? keyStorePassword.toCharArray() : new char[0];
            keyStore.load(is, password);

            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keyStore, password);

            return SslContextBuilder.forServer(kmf).build();
        }
    }

    public static void main(String[] args) {
        // 先创建 workerGroup 并注册 HttpClient（ProxyService 构造时依赖）
        EventLoopGroup workerGroup = new NioEventLoopGroup();
        HttpClient.register(workerGroup);

        BeanContainer.init();

        GatewayConfig config = BeanContainer.getBean(GatewayConfig.class);

        // 根据 SSL 配置决定监听端口和协议
        GatewayConfig.SslConfig ssl = config.getSsl() != null ? config.getSsl() : new GatewayConfig.SslConfig();
        boolean sslEnabled = Boolean.TRUE.equals(ssl.getEnabled());
        int port;
        SslContext sslContext = null;

        if (sslEnabled) {
            port = ssl.getPort() != null ? ssl.getPort() : 8443;
            try {
                sslContext = buildSslContext(ssl.getKeyStorePath(), ssl.getKeyStorePassword());
            } catch (Exception e) {
                log.error("SSL 初始化失败: {}", e.getMessage());
                throw new IllegalStateException("SSL 初始化失败", e);
            }
        } else {
            port = config.getNettyPort();
        }

        new GatewayServer(port, workerGroup, sslContext).run();
    }
}
