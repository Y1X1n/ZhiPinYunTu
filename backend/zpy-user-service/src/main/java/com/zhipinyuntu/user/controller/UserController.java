package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.PublicApi;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.ChangePasswordRequest;
import com.zhipinyuntu.user.dto.DeactivateRequest;
import com.zhipinyuntu.user.dto.UpdatePhoneRequest;
import com.zhipinyuntu.user.dto.UpdateProfileRequest;
import com.zhipinyuntu.user.dto.UserResponse;
import com.zhipinyuntu.user.service.UserAvatarService;
import com.zhipinyuntu.user.service.UserService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 个人中心接口（ACC-04 / M8 ACC-04 / ACC-05）：需登录态（{@code Authorization: Bearer <token>}），
 * 当前用户由 {@link UserContext}（JWT 解析结果）提供。
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/user")
public class UserController {

    private final UserService userService;
    private final UserAvatarService userAvatarService;

    public UserController(UserService userService, UserAvatarService userAvatarService) {
        this.userService = userService;
        this.userAvatarService = userAvatarService;
    }

    /**
     * 查询当前登录用户（不含 passwordHash）。
     */
    @GetMapping("/me")
    public Result<UserResponse> me() {
        return Result.ok(userService.getMe(UserContext.requireUid()));
    }

    /**
     * 修改当前用户昵称 / 头像 / 邮箱（body {@code {nickname?, avatarUrl?, email?}}）。
     */
    @PutMapping("/me")
    public Result<UserResponse> updateMe(@Valid @RequestBody UpdateProfileRequest request) {
        return Result.ok(userService.updateProfile(UserContext.requireUid(), request));
    }

    /**
     * 上传头像（M8）：multipart {@code file}（jpg/jpeg/png/webp ≤2MB；类型 60001、超限 60005、失败 60004），
     * 返回最新 {@link UserResponse}（含新 avatarUrl）。
     */
    @PostMapping("/me/avatar")
    public Result<UserResponse> uploadAvatar(@RequestParam(value = "file", required = false) MultipartFile file) {
        return Result.ok(userAvatarService.uploadAvatar(UserContext.requireUid(), file));
    }

    /**
     * 更换手机号（M8）：body {@code {newPhone, password}}；返回最新 {@link UserResponse}。
     */
    @PutMapping("/me/phone")
    public Result<UserResponse> changePhone(@Valid @RequestBody UpdatePhoneRequest request) {
        return Result.ok(userService.changePhone(UserContext.requireUid(), request));
    }

    /**
     * 账号注销（M8）：body {@code {password}}；成功 {@code data:null}。
     */
    @PostMapping("/me/deactivate")
    public Result<Void> deactivate(@Valid @RequestBody DeactivateRequest request) {
        userService.deactivate(UserContext.requireUid(), request);
        return Result.ok();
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
