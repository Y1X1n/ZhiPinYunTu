package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Roles 单测：非 ADMIN 一律 20003，ADMIN 返回 uid；未登录 20001。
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
}
