package com.zhipinyuntu.job.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Roles 单测：角色不符一律 20003，符合返回 uid；未登录 20001。
 */
class RolesTest {

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void requireHr_hrUser_returnsUid() {
        UserContext.set(new AuthUser(42L, "HR"));
        assertThat(Roles.requireHr()).isEqualTo(42L);
    }

    @Test
    void requireHr_seekerOrAdmin_throws20003() {
        UserContext.set(new AuthUser(5L, "SEEKER"));
        assertThatThrownBy(Roles::requireHr)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        UserContext.set(new AuthUser(1L, "ADMIN"));
        assertThatThrownBy(Roles::requireHr)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void requireAdmin_nonAdmin_throws20003() {
        UserContext.set(new AuthUser(42L, "HR"));
        assertThatThrownBy(Roles::requireAdmin)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        UserContext.set(new AuthUser(1L, "ADMIN"));
        assertThat(Roles.requireAdmin()).isEqualTo(1L);
    }

    @Test
    void requireAdminWithPermission_adminWithPermission_returnsUid() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        assertThat(Roles.requireAdmin("review:content")).isEqualTo(1L);

        UserContext.set(new AuthUser(1L, "ADMIN", java.util.List.of("review:content")));
        assertThat(Roles.requireAdmin("review:content")).isEqualTo(1L);

        UserContext.set(new AuthUser(1L, "ADMIN", java.util.List.of("*")));
        assertThat(Roles.requireAdmin("report:handle")).isEqualTo(1L);
    }

    @Test
    void requireAdminWithPermission_adminWithoutPermission_throws20003ForbiddenMessage() {
        UserContext.set(new AuthUser(1L, "ADMIN", java.util.List.of("dashboard:view")));
        assertThatThrownBy(() -> Roles.requireAdmin("report:handle"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20003);
                    assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
                });
    }

    @Test
    void requireAdminWithPermission_nonAdminOrAnonymous_throws20003Or20001() {
        UserContext.set(new AuthUser(42L, "HR"));
        assertThatThrownBy(() -> Roles.requireAdmin("review:content"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        UserContext.clear();
        assertThatThrownBy(() -> Roles.requireAdmin("review:content"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
    }

    @Test
    void requireSeeker_nonSeeker_throws20003() {
        UserContext.set(new AuthUser(42L, "HR"));
        assertThatThrownBy(Roles::requireSeeker)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        UserContext.set(new AuthUser(5L, "SEEKER"));
        assertThat(Roles.requireSeeker()).isEqualTo(5L);
    }

    @Test
    void requireHr_notLoggedIn_throws20001() {
        assertThatThrownBy(Roles::requireHr)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
    }
}
