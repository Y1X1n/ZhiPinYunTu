package com.zhipinyuntu.common.auth;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AdminPermissions 单测（M7_CONTRACTS §0.3）：角色校验、权限点校验、通配、旧 Token（permissions=null）兼容、requireAny。
 */
class AdminPermissionsTest {

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void nonAdmin_isForbiddenWithDefaultMessage() {
        UserContext.set(new AuthUser(2L, "HR"));

        assertThatThrownBy(() -> AdminPermissions.require("dashboard:view"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> {
                    BizException biz = (BizException) ex;
                    assertThat(biz.getCode()).isEqualTo(CommonErrorCode.FORBIDDEN.code());
                });
    }

    @Test
    void adminWithoutRequiredPermission_isForbiddenWithMessage() {
        UserContext.set(new AuthUser(3L, "ADMIN", List.of("dashboard:view", "review:content")));

        assertThatThrownBy(() -> AdminPermissions.require("system:manage"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> {
                    BizException biz = (BizException) ex;
                    assertThat(biz.getCode()).isEqualTo(CommonErrorCode.FORBIDDEN.code());
                    assertThat(biz.getMessage()).isEqualTo(AdminPermissions.FORBIDDEN_MESSAGE);
                });
    }

    @Test
    void adminWithPermission_returnsUid() {
        UserContext.set(new AuthUser(3L, "ADMIN", List.of("dashboard:view", "review:content")));

        assertThat(AdminPermissions.require("review:content")).isEqualTo(3L);
        assertThat(AdminPermissions.requireUser("dashboard:view").uid()).isEqualTo(3L);
    }

    @Test
    void legacyAdminWithoutPermissionsClaim_isUnrestricted() {
        UserContext.set(new AuthUser(1L, "ADMIN"));

        assertThat(AdminPermissions.require("admin:manage")).isEqualTo(1L);
    }

    @Test
    void wildcardAdmin_isAllowedEverything() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("*")));

        assertThat(AdminPermissions.require("admin:manage")).isEqualTo(1L);
        assertThat(AdminPermissions.requireAny("x:y", "z:w")).isEqualTo(1L);
    }

    @Test
    void requireAny_allowsWhenAnyPermissionMatches_elseForbidden() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("analytics:view")));

        assertThat(AdminPermissions.requireAny("dashboard:view", "analytics:view")).isEqualTo(1L);
        assertThatThrownBy(() -> AdminPermissions.requireAny("dashboard:view", "system:manage"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(20003));
    }

    @Test
    void unauthenticated_throwsUnauthenticated() {
        assertThatThrownBy(() -> AdminPermissions.require("dashboard:view"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(20001));
    }
}
