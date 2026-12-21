package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.PublicApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.AuthResponse;
import com.zhipinyuntu.user.dto.LoginRequest;
import com.zhipinyuntu.user.dto.RegisterRequest;
import com.zhipinyuntu.user.dto.ResetPasswordRequest;
import com.zhipinyuntu.user.dto.SendCodeRequest;
import com.zhipinyuntu.user.dto.SendCodeResponse;
import com.zhipinyuntu.user.service.AccountRecoveryService;
import com.zhipinyuntu.user.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口（ACC-01 注册 / ACC-02 登录 / M8 验证码与找回密码），均为公开接口（@PublicApi，免登录）。
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/user/auth")
public class AuthController {

    private final AuthService authService;
    private final AccountRecoveryService accountRecoveryService;

    public AuthController(AuthService authService, AccountRecoveryService accountRecoveryService) {
        this.authService = authService;
        this.accountRecoveryService = accountRecoveryService;
    }

    /**
     * 注册（ACC-01）：body {@code {phone, password, role, nickname?, code?}}；成功返回同登录 payload（自动登录）。
     */
    @PublicApi
    @PostMapping("/register")
    public Result<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
        return Result.ok(authService.register(request));
    }

    /**
     * 登录（ACC-02）：body {@code {phone, password}}；成功返回 {@code {token, expiresAt, user}}。
     */
    @PublicApi
    @PostMapping("/login")
    public Result<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return Result.ok(authService.login(request));
    }

    /**
     * 发送验证码（M8）：body {@code {scene, account}}；成功返回 {@code {channel, expiresInSeconds, cooldownSeconds}}。
     */
    @PublicApi
    @PostMapping("/code")
    public Result<SendCodeResponse> sendCode(@RequestBody SendCodeRequest request) {
        return Result.ok(accountRecoveryService.sendCode(request));
    }

    /**
     * 重置密码（M8）：body {@code {account, code, newPassword}}；成功 {@code data:null}。
     */
    @PublicApi
    @PostMapping("/password/reset")
    public Result<Void> resetPassword(@RequestBody ResetPasswordRequest request) {
        accountRecoveryService.resetPassword(request);
        return Result.ok();
    }
}
