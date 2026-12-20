package com.zhipinyuntu.company.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Roles 单测：HR / ADMIN 角色守卫（不符合返回 20003）。
 */
class RolesTest {

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void requireHr_withoutLogin_throws20001() {
        assertThatThrownBy(Roles::requireHr)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
    }

    @Test
    void requireHr_withSeeker_throws20003() {
        UserContext.set(new AuthUser(5L, "SEEKER"));
        assertThatThrownBy(Roles::requireHr)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void requireHr_withAdmin_throws20003() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        assertThatThrownBy(Roles::requireHr)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void requireHr_withHr_returnsUid() {
        UserContext.set(new AuthUser(42L, "HR"));
        assertThat(Roles.requireHr()).isEqualTo(42L);
    }

    @Test
    void requireAdmin_withHr_throws20003() {
        UserContext.set(new AuthUser(42L, "HR"));
        assertThatThrownBy(Roles::requireAdmin)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void requireAdmin_withAdmin_returnsUid() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        assertThat(Roles.requireAdmin()).isEqualTo(1L);
    }
}
