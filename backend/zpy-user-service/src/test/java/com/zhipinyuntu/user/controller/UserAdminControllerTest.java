package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.AdminUserItem;
import com.zhipinyuntu.user.dto.UpdateUserStatusRequest;
import com.zhipinyuntu.user.dto.WarnUserRequest;
import com.zhipinyuntu.user.service.AdminUserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * UserAdminController 单测：管理端接口角色守卫（非 ADMIN → 20003、未登录 → 20001）与 ADMIN 正常委托 service。
 */
@ExtendWith(MockitoExtension.class)
class UserAdminControllerTest {

    @Mock
    private AdminUserService adminUserService;

    private UserAdminController controller;

    @BeforeEach
    void setUp() {
        controller = new UserAdminController(adminUserService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void listUsers_seekerOrHr_throws20003() {
        UserContext.set(new AuthUser(5L, "SEEKER"));
        assertThatThrownBy(() -> controller.listUsers(null, null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        UserContext.set(new AuthUser(6L, "HR"));
        assertThatThrownBy(() -> controller.listUsers(null, null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        verifyNoInteractions(adminUserService);
    }

    @Test
    void updateStatus_seeker_throws20003() {
        UserContext.set(new AuthUser(5L, "SEEKER"));
        UpdateUserStatusRequest request = new UpdateUserStatusRequest("DISABLED");
        assertThatThrownBy(() -> controller.updateStatus(11L, request))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        verifyNoInteractions(adminUserService);
    }

    @Test
    void updateStatus_notLoggedIn_throws20001() {
        UpdateUserStatusRequest request = new UpdateUserStatusRequest("DISABLED");
        assertThatThrownBy(() -> controller.updateStatus(11L, request))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));

        verifyNoInteractions(adminUserService);
    }

    @Test
    void listUsers_notLoggedIn_throws20001() {
        assertThatThrownBy(() -> controller.listUsers(null, null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));

        verifyNoInteractions(adminUserService);
    }

    @Test
    void listUsers_admin_delegatesToService() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        PageResult<AdminUserItem> expected = PageResult.of(0, 1, 10, List.of());
        when(adminUserService.listUsers("SEEKER", "ACTIVE", "138", 1, 10)).thenReturn(expected);

        Result<PageResult<AdminUserItem>> result = controller.listUsers("SEEKER", "138", "ACTIVE", 1, 10);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }

    @Test
    void updateStatus_admin_delegatesToServiceWithAdminUid() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        AdminUserItem expected = new AdminUserItem(11L, "13812345678", "小明", null, "SEEKER", "DISABLED",
                OffsetDateTime.parse("2026-12-20T10:00:00+08:00"));
        when(adminUserService.updateStatus(1L, 11L, "DISABLED")).thenReturn(expected);

        Result<AdminUserItem> result = controller.updateStatus(11L, new UpdateUserStatusRequest("DISABLED"));

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }

    // ------------------------------------------------------------------ warn (M8)

    @Test
    void warnUser_seekerOrHr_throws20003() {
        UserContext.set(new AuthUser(5L, "SEEKER"));
        assertThatThrownBy(() -> controller.warnUser(11L, new WarnUserRequest("违规")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        UserContext.set(new AuthUser(6L, "HR"));
        assertThatThrownBy(() -> controller.warnUser(11L, new WarnUserRequest("违规")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        verifyNoInteractions(adminUserService);
    }

    @Test
    void warnUser_adminWithoutUserManagePermission_throws20003WithMessage() {
        UserContext.set(new AuthUser(10L, "ADMIN", java.util.List.of("log:view")));
        assertThatThrownBy(() -> controller.warnUser(11L, new WarnUserRequest("违规")))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20003);
                    assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
                });
        verifyNoInteractions(adminUserService);
    }

    @Test
    void warnUser_admin_delegatesWithAdminUidAndReason() {
        UserContext.set(new AuthUser(1L, "ADMIN"));

        Result<Void> result = controller.warnUser(11L, new WarnUserRequest("发布虚假信息"));

        assertThat(result.code()).isZero();
        assertThat(result.data()).isNull();
        verify(adminUserService).warnUser(1L, 11L, "发布虚假信息");
    }
}
