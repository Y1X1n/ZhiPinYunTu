package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Roles 单测：非 ADMIN 一律 20003，ADMIN 返回 uid；未登录 20001；
 * M7：带权限点重载委托 AdminPermissions（无权限 20003「无权限访问该功能」、permissions=null 旧 Token 不受限）。
 */
class RolesTest {

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void requireAdmin_admin_returnsUid() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        assertThat(Roles.requireAdmin()).isEqualTo(1L);
    }

    @Test
    void requireAdmin_nonAdmin_throws20003() {
        UserContext.set(new AuthUser(5L, "SEEKER"));
        assertThatThrownBy(Roles::requireAdmin)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        UserContext.set(new AuthUser(6L, "HR"));
        assertThatThrownBy(Roles::requireAdmin)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void requireAdmin_notLoggedIn_throws20001() {
        assertThatThrownBy(Roles::requireAdmin)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
    }

    @Test
    void requireAdminWithPermission_adminHasPermission_returnsUid() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("user:manage", "log:view")));
        assertThat(Roles.requireAdmin("user:manage")).isEqualTo(1L);
    }

    @Test
    void requireAdminWithPermission_wildcardOrLegacyNull_allowed() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("*")));
        assertThat(Roles.requireAdmin("system:manage")).isEqualTo(1L);

        UserContext.set(new AuthUser(1L, "ADMIN"));
        assertThat(Roles.requireAdmin("system:manage")).isEqualTo(1L);
    }

    @Test
    void requireAdminWithPermission_adminLackingPermission_throws20003WithMessage() {
        UserContext.set(new AuthUser(10L, "ADMIN", List.of("user:manage")));

        assertThatThrownBy(() -> Roles.requireAdmin("admin:manage"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20003);
                    assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
                });
    }

    @Test
    void requireAdminWithPermission_nonAdmin_throws20003DefaultMessage() {
        UserContext.set(new AuthUser(5L, "SEEKER", List.of("user:manage")));

        assertThatThrownBy(() -> Roles.requireAdmin("user:manage"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20003);
                    assertThat(ex.getMessage()).isEqualTo("无权限访问");
                });
    }

    @Test
    void requireAdminWithPermission_notLoggedIn_throws20001() {
        assertThatThrownBy(() -> Roles.requireAdmin("user:manage"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
    }

    @Test
    void requireAdminUser_returnsCurrentAuthUser() {
        AuthUser admin = new AuthUser(1L, "ADMIN", List.of("admin:manage"));
        UserContext.set(admin);
        assertThat(Roles.requireAdminUser()).isSameAs(admin);
        assertThat(Roles.requireAdminUser("admin:manage")).isSameAs(admin);

        UserContext.set(new AuthUser(5L, "SEEKER"));
        assertThatThrownBy(Roles::requireAdminUser)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }
}
