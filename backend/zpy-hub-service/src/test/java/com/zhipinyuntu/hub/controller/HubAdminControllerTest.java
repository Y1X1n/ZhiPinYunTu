package com.zhipinyuntu.hub.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.hub.dto.HubTaskItem;
import com.zhipinyuntu.hub.service.AiQuotaGate;
import com.zhipinyuntu.hub.service.HubTaskAdminService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * HubAdminController 单测：任务观测接口角色守卫（非 ADMIN → 20003、未登录 → 20001）与 ADMIN 正常委托 service；
 * 配额快照接口（M8_CONTRACTS §8）同样要求 ADMIN + log:view 权限点。
 */
@ExtendWith(MockitoExtension.class)
class HubAdminControllerTest {

    @Mock
    private HubTaskAdminService hubTaskAdminService;
    @Mock
    private AiQuotaGate aiQuotaGate;

    private HubAdminController controller;

    @BeforeEach
    void setUp() {
        controller = new HubAdminController(hubTaskAdminService, aiQuotaGate);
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

    @Test
    void quota_seekerOrHr_throws20003() {
        UserContext.set(new AuthUser(5L, "SEEKER"));
        assertThatThrownBy(() -> controller.quota())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        UserContext.set(new AuthUser(6L, "HR"));
        assertThatThrownBy(() -> controller.quota())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        verifyNoInteractions(aiQuotaGate);
    }

    @Test
    void quota_notLoggedIn_throws20001() {
        assertThatThrownBy(() -> controller.quota())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));

        verifyNoInteractions(aiQuotaGate);
    }

    @Test
    void quota_adminWithoutLogViewPermission_throws20003WithMessage() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("audit:company")));

        assertThatThrownBy(() -> controller.quota())
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20003);
                    assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
                });

        verifyNoInteractions(aiQuotaGate);
    }

    @Test
    void quota_adminWithLogViewPermission_returnsGateSnapshot() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("log:view")));
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("maxTotal", 3);
        snapshot.put("maxBatch", 1);
        snapshot.put("activeTotal", 0);
        snapshot.put("activeBatch", 0);
        snapshot.put("waitingHigh", 0);
        snapshot.put("waitingLow", 0);
        when(aiQuotaGate.snapshot()).thenReturn(snapshot);

        Result<Map<String, Object>> result = controller.quota();

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(snapshot);
        verifyNoInteractions(hubTaskAdminService);
    }
}
