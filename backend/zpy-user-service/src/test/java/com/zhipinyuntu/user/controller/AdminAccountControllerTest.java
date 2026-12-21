package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.domain.AdminPermissionCatalog.AdminPermissionItem;
import com.zhipinyuntu.user.dto.AdminAccountItem;
import com.zhipinyuntu.user.dto.AdminMeResponse;
import com.zhipinyuntu.user.dto.AdminRoleItem;
import com.zhipinyuntu.user.dto.CreateAdminRequest;
import com.zhipinyuntu.user.dto.CreateAdminRoleRequest;
import com.zhipinyuntu.user.dto.ResetAdminPasswordRequest;
import com.zhipinyuntu.user.dto.UpdateAdminAccountRoleRequest;
import com.zhipinyuntu.user.dto.UpdateAdminRoleRequest;
import com.zhipinyuntu.user.dto.UpdateAdminStatusRequest;
import com.zhipinyuntu.user.service.AdminAccountService;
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
 * AdminAccountController 单测：/me 任意 ADMIN 可访问；其余接口要求 admin:manage 权限点
 * （非 ADMIN / ADMIN 无权限 → 20003、未登录 → 20001），有权限时委托 service 并传递操作者 uid。
 */
@ExtendWith(MockitoExtension.class)
class AdminAccountControllerTest {

    @Mock
    private AdminAccountService adminAccountService;

    private AdminAccountController controller;

    @BeforeEach
    void setUp() {
        controller = new AdminAccountController(adminAccountService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private static void setAdminWith(String... permissions) {
        UserContext.set(new AuthUser(10L, "ADMIN", List.of(permissions)));
    }

    // ------------------------------------------------------------------ 权限校验

    @Test
    void me_anyAdminWithoutPermission_allowed() {
        UserContext.set(new AuthUser(10L, "ADMIN", List.of("user:manage")));
        AdminMeResponse expected = new AdminMeResponse(10L, "13800000010", "管理员", "ACTIVE",
                2L, "AUDITOR", "审核员", true, List.of("user:manage"));
        when(adminAccountService.me(10L)).thenReturn(expected);

        Result<AdminMeResponse> result = controller.me();

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }

    @Test
    void me_nonAdmin_throws20003() {
        UserContext.set(new AuthUser(5L, "SEEKER"));
        assertThatThrownBy(() -> controller.me())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(adminAccountService);
    }

    @Test
    void me_notLoggedIn_throws20001() {
        assertThatThrownBy(() -> controller.me())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
    }

    @Test
    void permissionEndpoints_adminWithoutAdminManage_throws20003WithMessage() {
        UserContext.set(new AuthUser(10L, "ADMIN", List.of("user:manage")));
        List<Runnable> calls = List.of(
                () -> controller.listPermissions(),
                () -> controller.listRoles(),
                () -> controller.createRole(new CreateAdminRoleRequest("C", "名", null, List.of("log:view"))),
                () -> controller.updateRole(1L, new UpdateAdminRoleRequest("名", null, null)),
                () -> controller.deleteRole(1L),
                () -> controller.listAdmins(null, null, null, 1, 10),
                () -> controller.createAdmin(new CreateAdminRequest("13800001111", null, "Passw0rd!", 2L)),
                () -> controller.updateAdminStatus(5L, new UpdateAdminStatusRequest("DISABLED")),
                () -> controller.updateAdminRole(5L, new UpdateAdminAccountRoleRequest(3L)),
                () -> controller.resetPassword(5L, new ResetAdminPasswordRequest("NewPass123")));
        for (Runnable call : calls) {
            assertThatThrownBy(call::run)
                    .isInstanceOfSatisfying(BizException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(20003);
                        assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
                    });
        }
        verifyNoInteractions(adminAccountService);
    }

    @Test
    void permissionEndpoints_nonAdmin_throws20003() {
        UserContext.set(new AuthUser(5L, "HR"));
        assertThatThrownBy(() -> controller.listRoles())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        assertThatThrownBy(() -> controller.listAdmins(null, null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(adminAccountService);
    }

    @Test
    void permissionEndpoints_legacyTokenWithoutPermsAllowed() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        when(adminAccountService.listPermissions()).thenReturn(List.of());

        Result<List<AdminPermissionItem>> result = controller.listPermissions();

        assertThat(result.code()).isZero();
    }

    @Test
    void permissionEndpoints_notLoggedIn_throws20001() {
        assertThatThrownBy(() -> controller.listRoles())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
    }

    // ------------------------------------------------------------------ 委托

    @Test
    void listRoles_withPermission_delegates() {
        setAdminWith("admin:manage");
        AdminRoleItem item = new AdminRoleItem(1L, "SUPER_ADMIN", "超级管理员", null, List.of("*"), true, 1L,
                OffsetDateTime.parse("2026-12-21T10:00:00+08:00"), OffsetDateTime.parse("2026-12-21T10:00:00+08:00"));
        when(adminAccountService.listRoles()).thenReturn(List.of(item));

        Result<List<AdminRoleItem>> result = controller.listRoles();

        assertThat(result.code()).isZero();
        assertThat(result.data()).containsExactly(item);
    }

    @Test
    void createRole_andUpdateRole_delegate() {
        setAdminWith("admin:manage");
        CreateAdminRoleRequest createRequest = new CreateAdminRoleRequest("CUSTOM", "自定义", null, List.of("log:view"));
        AdminRoleItem created = new AdminRoleItem(5L, "CUSTOM", "自定义", null, List.of("log:view"), false, 0L,
                OffsetDateTime.parse("2026-12-21T10:00:00+08:00"), OffsetDateTime.parse("2026-12-21T10:00:00+08:00"));
        when(adminAccountService.createRole(10L, createRequest)).thenReturn(created);
        assertThat(controller.createRole(createRequest).data()).isSameAs(created);

        UpdateAdminRoleRequest updateRequest = new UpdateAdminRoleRequest("新名", null, null);
        when(adminAccountService.updateRole(10L, 5L, updateRequest)).thenReturn(created);
        assertThat(controller.updateRole(5L, updateRequest).data()).isSameAs(created);

        controller.deleteRole(5L);
        verify(adminAccountService).deleteRole(10L, 5L);
    }

    @Test
    void listAdmins_delegatesWithParams() {
        setAdminWith("*");
        PageResult<AdminAccountItem> expected = PageResult.of(0, 1, 10, List.of());
        when(adminAccountService.listAdmins("138", "ACTIVE", 2L, 1, 10)).thenReturn(expected);

        Result<PageResult<AdminAccountItem>> result = controller.listAdmins("138", "ACTIVE", 2L, 1, 10);

        assertThat(result.data()).isSameAs(expected);
    }

    @Test
    void adminMutations_delegateWithOperatorUid() {
        setAdminWith("admin:manage");
        CreateAdminRequest createRequest = new CreateAdminRequest("13800001111", null, "Passw0rd!", 2L);
        AdminAccountItem item = new AdminAccountItem(20L, "13800001111", "小王", "ACTIVE", 2L, "AUDITOR", "审核员",
                true, OffsetDateTime.parse("2026-12-21T10:00:00+08:00"));
        when(adminAccountService.createAdmin(10L, createRequest)).thenReturn(item);
        assertThat(controller.createAdmin(createRequest).data()).isSameAs(item);

        when(adminAccountService.updateAdminStatus(10L, 20L, "DISABLED")).thenReturn(item);
        assertThat(controller.updateAdminStatus(20L, new UpdateAdminStatusRequest("DISABLED")).data()).isSameAs(item);

        UpdateAdminAccountRoleRequest roleRequest = new UpdateAdminAccountRoleRequest(3L);
        when(adminAccountService.updateAdminRole(10L, 20L, roleRequest)).thenReturn(item);
        assertThat(controller.updateAdminRole(20L, roleRequest).data()).isSameAs(item);

        ResetAdminPasswordRequest resetRequest = new ResetAdminPasswordRequest("NewPass123");
        Result<Void> resetResult = controller.resetPassword(20L, resetRequest);
        assertThat(resetResult.code()).isZero();
        assertThat(resetResult.data()).isNull();
        verify(adminAccountService).resetPassword(10L, 20L, resetRequest);
    }

    @Test
    void listPermissions_delegates() {
        setAdminWith("admin:manage");
        List<AdminPermissionItem> catalog = List.of(new AdminPermissionItem("dashboard:view", "数据总览", "总览"));
        when(adminAccountService.listPermissions()).thenReturn(catalog);

        assertThat(controller.listPermissions().data()).isSameAs(catalog);
    }
}
