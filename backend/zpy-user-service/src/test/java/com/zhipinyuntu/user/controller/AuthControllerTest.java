package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.AuthResponse;
import com.zhipinyuntu.user.dto.LoginRequest;
import com.zhipinyuntu.user.dto.RegisterRequest;
import com.zhipinyuntu.user.dto.ResetPasswordRequest;
import com.zhipinyuntu.user.dto.SendCodeRequest;
import com.zhipinyuntu.user.dto.SendCodeResponse;
import com.zhipinyuntu.user.service.AccountRecoveryService;
import com.zhipinyuntu.user.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AuthController 单测（M8）：验证码发送与找回密码路由委托 AccountRecoveryService，
 * 注册 / 登录路由委托 AuthService，统一包装 Result 信封。
 */
@ExtendWith(MockitoExtension.class)
class AuthControllerTest {

    @Mock
    private AuthService authService;
    @Mock
    private AccountRecoveryService accountRecoveryService;

    private AuthController controller;

    @BeforeEach
    void setUp() {
        controller = new AuthController(authService, accountRecoveryService);
    }

    @Test
    void sendCode_delegatesAndWrapsResult() {
        SendCodeRequest request = new SendCodeRequest("RESET_PASSWORD", "user@example.com");
        SendCodeResponse expected = new SendCodeResponse("EMAIL", 600, 60);
        when(accountRecoveryService.sendCode(request)).thenReturn(expected);

        Result<SendCodeResponse> result = controller.sendCode(request);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }

    @Test
    void resetPassword_delegatesAndReturnsNullData() {
        ResetPasswordRequest request = new ResetPasswordRequest("13912345678", "123456", "NewPass123");

        Result<Void> result = controller.resetPassword(request);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isNull();
        verify(accountRecoveryService).resetPassword(request);
    }

    @Test
    void register_delegatesToAuthService() {
        RegisterRequest request = new RegisterRequest("13900000001", "Passw0rd!", "SEEKER", null, "123456");
        AuthResponse expected = new AuthResponse("token", null, null);
        when(authService.register(request)).thenReturn(expected);

        Result<AuthResponse> result = controller.register(request);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }

    @Test
    void login_delegatesToAuthService() {
        LoginRequest request = new LoginRequest("13900000001", "Passw0rd!");
        AuthResponse expected = new AuthResponse("token", null, null);
        when(authService.login(request)).thenReturn(expected);

        Result<AuthResponse> result = controller.login(request);

        assertThat(result.data()).isSameAs(expected);
    }
}
