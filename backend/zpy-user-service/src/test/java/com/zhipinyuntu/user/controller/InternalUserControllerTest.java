package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.InternalUserContactResponse;
import com.zhipinyuntu.user.dto.InternalUserResponse;
import com.zhipinyuntu.user.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * InternalUserController 单测：按手机号内部查询接口委托 service（鉴权由 AuthInterceptor 的 @InternalApi 规则保证）。
 */
@ExtendWith(MockitoExtension.class)
class InternalUserControllerTest {

    @Mock
    private UserService userService;

    private InternalUserController controller;

    @BeforeEach
    void setUp() {
        controller = new InternalUserController(userService);
    }

    @Test
    void getByPhone_delegatesToServiceAndWrapsResult() {
        InternalUserResponse expected = new InternalUserResponse(11L, "小招", "13912345678", "HR", "ACTIVE");
        when(userService.getByPhone("13912345678")).thenReturn(expected);

        Result<InternalUserResponse> result = controller.getByPhone("13912345678");

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }

    @Test
    void getByPhone_notFound_propagates21001() {
        when(userService.getByPhone("13900000000")).thenThrow(new BizException(21001, "用户不存在"));

        assertThatThrownBy(() -> controller.getByPhone("13900000000"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));
    }

    @Test
    void getByPhone_invalidPhone_propagates10002() {
        when(userService.getByPhone("123")).thenThrow(new BizException(10002, "手机号格式不正确"));

        assertThatThrownBy(() -> controller.getByPhone("123"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    @Test
    void getContact_delegatesToServiceAndWrapsResult() {
        InternalUserContactResponse expected = new InternalUserContactResponse(11L, "13912345678",
                "user@example.com", "小招", "ACTIVE");
        when(userService.getContact(11L)).thenReturn(expected);

        Result<InternalUserContactResponse> result = controller.getContact(11L);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }

    @Test
    void getContact_notFound_propagates21001() {
        when(userService.getContact(999L)).thenThrow(new BizException(21001, "用户不存在"));

        assertThatThrownBy(() -> controller.getContact(999L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(21001));
    }
}
