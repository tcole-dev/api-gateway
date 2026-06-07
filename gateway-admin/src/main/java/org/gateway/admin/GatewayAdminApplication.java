package org.gateway.admin;

import io.github.cdimascio.dotenv.Dotenv;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@MapperScan("org.gateway.admin.mapper")
public class GatewayAdminApplication {

    public static void main(String[] args) {
        // 加载 .env 到系统属性（系统环境变量优先级更高，会自动覆盖）
        Dotenv dotenv = Dotenv.configure()
                .ignoreIfMissing()
                .systemProperties()
                .load();

        SpringApplication.run(GatewayAdminApplication.class, args);
    }
}
