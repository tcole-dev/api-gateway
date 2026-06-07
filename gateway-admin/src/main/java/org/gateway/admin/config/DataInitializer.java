package org.gateway.admin.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.gateway.admin.entity.AdminUser;
import org.gateway.admin.mapper.AdminUserMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 数据初始化器
 * 启动时检查默认管理员是否存在，不存在则创建
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataInitializer implements CommandLineRunner {

    private final AdminUserMapper userMapper;
    private final PasswordEncoder passwordEncoder;

    @Value("${admin.default-password:admin123}")
    private String defaultPassword;

    @Override
    public void run(String... args) {
        Long count = userMapper.selectCount(
                new LambdaQueryWrapper<AdminUser>().eq(AdminUser::getUsername, "admin")
        );
        if (count == 0) {
            AdminUser user = new AdminUser();
            user.setUsername("admin");
            user.setPassword(passwordEncoder.encode(defaultPassword));
            userMapper.insert(user);
            log.info("已创建默认管理员: admin（密码已加密存储）");
        }
    }
}
