package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.ChangePasswordRequest;
import com.zhipinyuntu.user.dto.DeactivateRequest;
import com.zhipinyuntu.user.dto.UpdatePhoneRequest;
import com.zhipinyuntu.user.dto.UpdateProfileRequest;
import com.zhipinyuntu.user.dto.UserResponse;
import com.zhipinyuntu.user.service.UserAvatarService;
import com.zhipinyuntu.user.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * UserController 单测（M8）：个人中心接口委托 service 并携带当前登录 uid；
 * 未登录 20001；头像上传 / 更换手机号 / 注销路由正确接线。
 */
@ExtendWith(MockitoExtension.class)
class UserControllerTest {

    @Mock
    private UserService userService;
    @Mock
    private UserAvatarService userAvatarService;

    private UserController controller;
    private final UserResponse expected = new UserResponse(11L, "13912345678", "小招",
            "/api/user/files/public/user/avatar/11/a.png", "SEEKER", "ACTIVE", "user@example.com");

    @BeforeEach
    void setUp() {
        controller = new UserController(userService, userAvatarService);
        UserContext.set(new AuthUser(11L, "SEEKER"));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void me_delegatesWithCurrentUid() {
        when(userService.getMe(11L)).thenReturn(expected);

        Result<UserResponse> result = controller.me();

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
        assertThat(result.data().email()).isEqualTo("user@example.com");
    }

    @Test
    void updateMe_delegatesWithEmail() {
        UpdateProfileRequest request = new UpdateProfileRequest("小招", null, "user@example.com");
        when(userService.updateProfile(11L, request)).thenReturn(expected);

        Result<UserResponse> result = controller.updateMe(request);

        assertThat(result.data()).isSameAs(expected);
        verify(userService).updateProfile(11L, request);
    }

    @Test
    void uploadAvatar_delegatesWithFile() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[]{1, 2, 3});
        when(userAvatarService.uploadAvatar(11L, file)).thenReturn(expected);

        Result<UserResponse> result = controller.uploadAvatar(file);

        assertThat(result.data()).isSameAs(expected);
        verify(userAvatarService).uploadAvatar(11L, file);
    }

    @Test
    void changePhone_delegatesWithRequest() {
        UpdatePhoneRequest request = new UpdatePhoneRequest("13900002222", "Passw0rd!");
        when(userService.changePhone(11L, request)).thenReturn(expected);

        Result<UserResponse> result = controller.changePhone(request);

        assertThat(result.data()).isSameAs(expected);
        verify(userService).changePhone(11L, request);
    }

    @Test
    void deactivate_delegatesAndReturnsNullData() {
        DeactivateRequest request = new DeactivateRequest("Passw0rd!");

        Result<Void> result = controller.deactivate(request);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isNull();
        verify(userService).deactivate(11L, request);
    }

    @Test
    void changePassword_delegatesWithRequest() {
        ChangePasswordRequest request = new ChangePasswordRequest("OldPass123", "NewPass123");
        controller.changePassword(request);
        verify(userService).changePassword(11L, request);
    }

    @Test
    void notLoggedIn_throws20001WithoutCallingServices() {
        UserContext.clear();

        assertThatThrownBy(() -> controller.me())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
        assertThatThrownBy(() -> controller.deactivate(new DeactivateRequest("Passw0rd!")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
        verifyNoInteractions(userService, userAvatarService);
    }
}
