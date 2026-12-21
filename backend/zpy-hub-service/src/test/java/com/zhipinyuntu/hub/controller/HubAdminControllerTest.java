package com.zhipinyuntu.hub.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.hub.dto.HubTaskItem;
import com.zhipinyuntu.hub.service.HubTaskAdminService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * HubAdminController 单测：任务观测接口角色守卫（非 ADMIN → 20003、未登录 → 20001）与 ADMIN 正常委托 service。
 */
@ExtendWith(MockitoExtension.class)
class HubAdminControllerTest {

    @Mock
    private HubTaskAdminService hubTaskAdminService;

    private HubAdminController controller;

    @BeforeEach
    void setUp() {
        controller = new HubAdminController(hubTaskAdminService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void listTasks_seekerOrHr_throws20003() {
        UserContext.set(new AuthUser(5L, "SEEKER"));
        assertThatThrownBy(() -> controller.listTasks(null, null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        UserContext.set(new AuthUser(6L, "HR"));
        assertThatThrownBy(() -> controller.listTasks("FAILED", null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        verifyNoInteractions(hubTaskAdminService);
    }

    @Test
    void listTasks_notLoggedIn_throws20001() {
        assertThatThrownBy(() -> controller.listTasks(null, null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));

        verifyNoInteractions(hubTaskAdminService);
    }

    @Test
    void listTasks_admin_delegatesToService() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        PageResult<HubTaskItem> expected = PageResult.of(0L, 2, 5, List.of());
        when(hubTaskAdminService.listTasks("FAILED", "MATCH_EVALUATE", "24", 2, 5)).thenReturn(expected);

        Result<PageResult<HubTaskItem>> result = controller.listTasks("FAILED", "MATCH_EVALUATE", "24", 2, 5);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }

    @Test
    void listTasks_adminWithoutLogViewPermission_throws20003WithMessage() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("audit:company")));

        assertThatThrownBy(() -> controller.listTasks(null, null, null, 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20003);
                    assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
                });

        verifyNoInteractions(hubTaskAdminService);
    }

    @Test
    void listTasks_adminWithLogViewPermission_delegatesToService() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("log:view")));
        PageResult<HubTaskItem> expected = PageResult.of(0L, 1, 10, List.of());
        when(hubTaskAdminService.listTasks(null, null, null, 1, 10)).thenReturn(expected);

        Result<PageResult<HubTaskItem>> result = controller.listTasks(null, null, null, 1, 10);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }
}
