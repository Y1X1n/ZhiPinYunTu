package com.zhipinyuntu.analytics.controller;

import com.zhipinyuntu.analytics.dto.AdminDashboardResponse;
import com.zhipinyuntu.analytics.dto.AuditLogItem;
import com.zhipinyuntu.analytics.dto.HrDashboardResponse;
import com.zhipinyuntu.analytics.dto.InsightResponse;
import com.zhipinyuntu.analytics.dto.JobStats;
import com.zhipinyuntu.analytics.dto.OfferStats;
import com.zhipinyuntu.analytics.service.AnalyticsService;
import com.zhipinyuntu.analytics.service.AuditLogService;
import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AnalyticsController 单测：角色守卫（HR 接口要求 HR、ADMIN 接口要求 ADMIN，否则 20003；未认证 20001）、
 * 操作日志接口（audit-logs）角色守卫与成功返回透传。
 */
@ExtendWith(MockitoExtension.class)
class AnalyticsControllerTest {

    private static final String AUTH = "Bearer token";

    @Mock
    private AnalyticsService analyticsService;
    @Mock
    private AuditLogService auditLogService;

    private AnalyticsController controller;

    @BeforeEach
    void setUp() {
        controller = new AnalyticsController(analyticsService, auditLogService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private static HrDashboardResponse hrDashboard() {
        return new HrDashboardResponse(
                new JobStats(0, 0, 0, 0, 0),
                new HrDashboardResponse.ApplicationStats(0, Map.of(), 0, null),
                new HrDashboardResponse.InterviewStats(0, 0, 0),
                new OfferStats(0, 0, 0, 0, 0),
                List.of(),
                new HrDashboardResponse.Conversion(0.0, 0.0));
    }

    private static AdminDashboardResponse adminDashboard() {
        return new AdminDashboardResponse(
                new AdminDashboardResponse.Users(1, 2, 3),
                new AdminDashboardResponse.Companies(4, 1, 1, 1),
                new JobStats(0, 0, 0, 0, 0),
                new AdminDashboardResponse.Applications(0, Map.of()),
                new AdminDashboardResponse.Interviews(0, 0),
                new OfferStats(0, 0, 0, 0, 0),
                new AdminDashboardResponse.Hub(0, 0, 0, 0, 0.0),
                List.of());
    }

    private static void assertBizCode(ThrowingCall call, int expectedCode) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(BizException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(expectedCode));
    }

    @FunctionalInterface
    private interface ThrowingCall {
        void run();
    }

    @Test
    void hrDashboard_hrRole_returnsServiceDashboard() {
        UserContext.set(new AuthUser(3, "HR"));
        HrDashboardResponse dashboard = hrDashboard();
        when(analyticsService.hrDashboard(AUTH)).thenReturn(dashboard);

        Result<HrDashboardResponse> result = controller.hrDashboard(AUTH);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(dashboard);
    }

    @Test
    void hrDashboard_seekerRole_forbidden20003() {
        UserContext.set(new AuthUser(2, "SEEKER"));

        assertBizCode(() -> controller.hrDashboard(AUTH), 20003);
        verifyNoInteractions(analyticsService);
    }

    @Test
    void hrInsight_adminRole_forbidden20003() {
        UserContext.set(new AuthUser(1, "ADMIN"));

        assertBizCode(() -> controller.hrInsight(AUTH), 20003);
        verifyNoInteractions(analyticsService);
    }

    @Test
    void hrInsight_hrRole_returnsInsight() {
        UserContext.set(new AuthUser(3, "HR"));
        InsightResponse insight = new InsightResponse("总结", List.of("h1", "h2"), List.of("s1", "s2"));
        when(analyticsService.hrInsight(AUTH)).thenReturn(insight);

        Result<InsightResponse> result = controller.hrInsight(AUTH);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(insight);
    }

    @Test
    void adminDashboard_hrRole_forbidden20003() {
        UserContext.set(new AuthUser(3, "HR"));

        assertBizCode(() -> controller.adminDashboard(), 20003);
        verifyNoInteractions(analyticsService);
    }

    @Test
    void adminDashboard_seekerRole_forbidden20003() {
        UserContext.set(new AuthUser(2, "SEEKER"));

        assertBizCode(() -> controller.adminDashboard(), 20003);
        verifyNoInteractions(analyticsService);
    }

    @Test
    void adminInsight_seekerRole_forbidden20003() {
        UserContext.set(new AuthUser(2, "SEEKER"));

        assertBizCode(() -> controller.adminInsight(), 20003);
        verifyNoInteractions(analyticsService);
    }

    @Test
    void adminDashboard_adminRole_returnsDashboard() {
        UserContext.set(new AuthUser(1, "ADMIN"));
        AdminDashboardResponse dashboard = adminDashboard();
        when(analyticsService.adminDashboard()).thenReturn(dashboard);

        Result<AdminDashboardResponse> result = controller.adminDashboard();

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(dashboard);
    }

    @Test
    void adminInsight_adminRole_returnsInsight() {
        UserContext.set(new AuthUser(1, "ADMIN"));
        InsightResponse insight = new InsightResponse("平台总结", List.of("h1", "h2"), List.of("s1", "s2"));
        when(analyticsService.adminInsight()).thenReturn(insight);

        Result<InsightResponse> result = controller.adminInsight();

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(insight);
    }

    @Test
    void adminDashboard_withoutLogin_throws20001() {
        // 运行时由 AuthInterceptor 返回 HTTP 401（code 20001）；此处验证控制器兜底
        assertBizCode(() -> controller.adminDashboard(), 20001);
        verifyNoInteractions(analyticsService);
    }

    // ------------------------------------------------------------------ audit-logs（M4 §3.2）

    @Test
    void auditLogs_seekerOrHr_forbidden20003() {
        UserContext.set(new AuthUser(2, "SEEKER"));
        assertBizCode(() -> controller.auditLogs(null, 1, 10), 20003);

        UserContext.set(new AuthUser(3, "HR"));
        assertBizCode(() -> controller.auditLogs("JOB_REVIEW", 1, 10), 20003);

        verifyNoInteractions(auditLogService);
    }

    @Test
    void auditLogs_withoutLogin_throws20001() {
        assertBizCode(() -> controller.auditLogs(null, 1, 10), 20001);
        verifyNoInteractions(auditLogService);
    }

    @Test
    void auditLogs_adminRole_delegatesToService() {
        UserContext.set(new AuthUser(1, "ADMIN"));
        PageResult<AuditLogItem> expected = PageResult.of(1L, 2, 5, List.of(new AuditLogItem(
                "JOB_REVIEW-11", "JOB_REVIEW", 1L, "JOB", 11L, "职位审核：通过", "risk_level: LOW",
                OffsetDateTime.parse("2026-12-21T10:00:00+08:00"))));
        when(auditLogService.listAuditLogs("JOB_REVIEW", 2, 5)).thenReturn(expected);

        Result<PageResult<AuditLogItem>> result = controller.auditLogs("JOB_REVIEW", 2, 5);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }

    // ------------------------------------------------------------------ 权限点（M7_CONTRACTS §0.1 / §3.2）

    @Test
    void adminDashboard_adminWithoutDashboardOrAnalyticsPermission_forbidden20003WithMessage() {
        UserContext.set(new AuthUser(1, "ADMIN", List.of("audit:company", "log:view")));

        assertThatThrownBy(controller::adminDashboard).isInstanceOfSatisfying(BizException.class, ex -> {
            assertThat(ex.getCode()).isEqualTo(20003);
            assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
        });
        verifyNoInteractions(analyticsService);
    }

    @Test
    void adminDashboard_adminWithEitherDashboardOrAnalyticsPermission_allowed() {
        AdminDashboardResponse dashboard = adminDashboard();
        when(analyticsService.adminDashboard()).thenReturn(dashboard);

        for (String perm : new String[]{"dashboard:view", "analytics:view", "*"}) {
            UserContext.set(new AuthUser(1, "ADMIN", List.of(perm)));
            Result<AdminDashboardResponse> result = controller.adminDashboard();
            assertThat(result.code()).as("perm %s", perm).isZero();
            assertThat(result.data()).as("perm %s", perm).isSameAs(dashboard);
        }
    }

    @Test
    void adminInsight_adminWithDashboardViewOnly_forbidden20003WithMessage() {
        UserContext.set(new AuthUser(1, "ADMIN", List.of("dashboard:view")));

        assertThatThrownBy(controller::adminInsight).isInstanceOfSatisfying(BizException.class, ex -> {
            assertThat(ex.getCode()).isEqualTo(20003);
            assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
        });
        verifyNoInteractions(analyticsService);
    }

    @Test
    void adminInsight_adminWithAnalyticsView_allowed() {
        UserContext.set(new AuthUser(1, "ADMIN", List.of("analytics:view")));
        InsightResponse insight = new InsightResponse("平台总结", List.of("h1"), List.of("s1"));
        when(analyticsService.adminInsight()).thenReturn(insight);

        Result<InsightResponse> result = controller.adminInsight();

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(insight);
    }

    @Test
    void auditLogs_adminWithoutLogViewPermission_forbidden20003WithMessage() {
        UserContext.set(new AuthUser(1, "ADMIN", List.of("dashboard:view", "analytics:view")));

        assertThatThrownBy(() -> controller.auditLogs(null, 1, 10)).isInstanceOfSatisfying(BizException.class, ex -> {
            assertThat(ex.getCode()).isEqualTo(20003);
            assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
        });
        verifyNoInteractions(auditLogService);
    }

    @Test
    void auditLogs_adminWithLogViewPermission_delegatesToService() {
        UserContext.set(new AuthUser(1, "ADMIN", List.of("log:view")));
        PageResult<AuditLogItem> expected = PageResult.of(0L, 1, 10, List.of());
        when(auditLogService.listAuditLogs(null, 1, 10)).thenReturn(expected);

        Result<PageResult<AuditLogItem>> result = controller.auditLogs(null, 1, 10);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }
}
