package com.zhipinyuntu.fair.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Roles 角色守卫单测（M1_CONTRACTS §0）：HR / ADMIN 角色不符返回 20003。
 */
class RolesTest {

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void requireHr_returnsUidForHr_andRejectsOtherRoles() {
        UserContext.set(new AuthUser(7L, "HR"));
        assertThat(Roles.requireHr()).isEqualTo(7L);

        for (String role : new String[]{"ADMIN", "SEEKER"}) {
            UserContext.set(new AuthUser(8L, role));
            assertThatThrownBy(Roles::requireHr)
                    .as("role %s", role)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        }
    }

    @Test
    void requireAdmin_returnsUidForAdmin_andRejectsOtherRoles() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        assertThat(Roles.requireAdmin()).isEqualTo(1L);

        for (String role : new String[]{"HR", "SEEKER"}) {
            UserContext.set(new AuthUser(2L, role));
            assertThatThrownBy(Roles::requireAdmin)
                    .as("role %s", role)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        }
    }

    @Test
    void noLoginContext_throws20001() {
        UserContext.clear();
        assertThatThrownBy(Roles::requireHr)
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
    }
}
