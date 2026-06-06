package org.gateway.admin.controller;

import lombok.RequiredArgsConstructor;
import org.gateway.admin.common.Result;
import org.gateway.admin.entity.AdminUser;
import org.gateway.admin.service.AuthService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 认证与用户管理控制器
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    /**
     * 登录
     */
    @PostMapping("/login")
    public Result<Map<String, Object>> login(@RequestBody Map<String, String> body) {
        String username = body.get("username");
        String password = body.get("password");
        if (username == null || password == null) {
            return Result.fail(400, "用户名和密码不能为空");
        }
        return Result.ok(authService.login(username, password));
    }

    /**
     * 获取当前用户信息
     */
    @GetMapping("/me")
    public Result<Map<String, Object>> me(@RequestHeader(value = "Authorization", required = false) String auth) {
        if (auth == null || !auth.startsWith("Bearer ")) {
            return Result.fail(401, "未登录");
        }
        try {
            var claims = authService.parseToken(auth.substring(7));
            return Result.ok(Map.of(
                    "userId", claims.getSubject(),
                    "username", claims.get("username", String.class)
            ));
        } catch (Exception e) {
            return Result.fail(401, "Token无效或已过期");
        }
    }

    // ==================== 用户管理 ====================

    /**
     * 用户列表
     */
    @GetMapping("/users")
    public Result<List<AdminUser>> listUsers() {
        return Result.ok(authService.listUsers());
    }

    /**
     * 创建用户
     */
    @PostMapping("/users")
    public Result<Void> createUser(@RequestBody Map<String, String> body) {
        authService.createUser(body.get("username"), body.get("password"));
        return Result.ok("创建成功", null);
    }

    /**
     * 删除用户
     */
    @DeleteMapping("/users/{id}")
    public Result<Void> deleteUser(@PathVariable Long id,
                                   @RequestHeader("Authorization") String auth) {
        String username = authService.parseToken(auth.substring(7)).get("username", String.class);
        authService.deleteUser(id, username);
        return Result.ok("删除成功", null);
    }

    /**
     * 修改密码
     */
    @PutMapping("/users/{id}/password")
    public Result<Void> changePassword(@PathVariable Long id, @RequestBody Map<String, String> body) {
        authService.changePassword(id, body.get("oldPassword"), body.get("newPassword"));
        return Result.ok("密码已修改", null);
    }
}
