package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.ChangePasswordRequest;
import com.zhipinyuntu.user.dto.UpdateProfileRequest;
import com.zhipinyuntu.user.dto.UserResponse;
import com.zhipinyuntu.user.service.UserService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 个人中心接口（ACC-04）：需登录态（{@code Authorization: Bearer <token>}），
 * 当前用户由 {@link UserContext}（JWT 解析结果）提供。
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/user")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    /**
     * 查询当前登录用户（不含 passwordHash）。
     */
    @GetMapping("/me")
    public Result<UserResponse> me() {
        return Result.ok(userService.getMe(UserContext.requireUid()));
    }

    /**
     * 修改当前用户昵称 / 头像（body {@code {nickname?, avatarUrl?}}）。
     */
    @PutMapping("/me")
    public Result<UserResponse> updateMe(@Valid @RequestBody UpdateProfileRequest request) {
        return Result.ok(userService.updateProfile(UserContext.requireUid(), request));
    }

    /**
     * 修改密码（body {@code {oldPassword, newPassword}}，新密码 ≥ 8 位；旧密码错误返回 20004）。
     */
    @PutMapping("/me/password")
    public Result<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        userService.changePassword(UserContext.requireUid(), request);
        return Result.ok();
    }
}
