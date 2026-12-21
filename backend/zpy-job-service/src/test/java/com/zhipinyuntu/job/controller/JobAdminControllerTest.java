package com.zhipinyuntu.job.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.job.service.JobAuditService;
import com.zhipinyuntu.job.service.JobExpireService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * JobAdminController 单测（M6_CONTRACTS §2）：expire-scan 的 ADMIN 角色守卫
 * （非 ADMIN → 20003、未登录 → 20001）、ADMIN 触发返回 {expired, jobIds}。
 */
@ExtendWith(MockitoExtension.class)
class JobAdminControllerTest {

    @Mock
    private JobAuditService jobAuditService;
    @Mock
    private JobExpireService jobExpireService;

    private JobAdminController controller;

    @BeforeEach
    void setUp() {
        controller = new JobAdminController(jobAuditService, jobExpireService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void expireScan_withoutLogin_throws20001() {
        assertThatThrownBy(() -> controller.expireScan())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
        verifyNoInteractions(jobExpireService, jobAuditService);
    }

    @Test
    void expireScan_nonAdmin_throws20003() {
        for (String role : new String[]{"HR", "SEEKER"}) {
            UserContext.set(new AuthUser(42L, role));
            assertThatThrownBy(() -> controller.expireScan())
                    .as("role %s", role)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        }
        verifyNoInteractions(jobExpireService, jobAuditService);
    }

    @Test
    void expireScan_adminWithoutReviewContentPermission_throws20003() {
        UserContext.set(new AuthUser(1L, "ADMIN", java.util.List.of("dashboard:view")));
        assertThatThrownBy(() -> controller.expireScan())
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20003);
                    assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
                });
        verifyNoInteractions(jobExpireService, jobAuditService);
    }

    @Test
    void expireScan_adminWithReviewContentPermission_allowed() {
        UserContext.set(new AuthUser(1L, "ADMIN", java.util.List.of("review:content")));
        JobExpireService.ExpireResult expected = new JobExpireService.ExpireResult(0, List.of());
        when(jobExpireService.expireJobs()).thenReturn(expected);

        assertThat(controller.expireScan().data()).isSameAs(expected);
        verify(jobExpireService).expireJobs();
    }

    @Test
    void expireScan_admin_delegatesAndReturnsExpiredJobIds() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        JobExpireService.ExpireResult expected = new JobExpireService.ExpireResult(2, List.of(11L, 12L));
        when(jobExpireService.expireJobs()).thenReturn(expected);

        Result<JobExpireService.ExpireResult> result = controller.expireScan();

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
        assertThat(result.data().expired()).isEqualTo(2);
        assertThat(result.data().jobIds()).containsExactly(11L, 12L);
        verify(jobExpireService).expireJobs();
        verifyNoInteractions(jobAuditService);
    }

    // ------------------------------------------------------------------ M8 向量回填

    @Test
    void reindexVectors_withoutLogin_throws20001() {
        assertThatThrownBy(() -> controller.reindexVectors())
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
        verifyNoInteractions(jobAuditService);
    }

    @Test
    void reindexVectors_adminWithoutReviewContentPermission_throws20003() {
        UserContext.set(new AuthUser(1L, "ADMIN", java.util.List.of("system:manage")));
        assertThatThrownBy(() -> controller.reindexVectors())
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20003);
                    assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
                });
        verifyNoInteractions(jobAuditService);
    }

    @Test
    void reindexVectors_adminWithReviewContentPermission_delegates() {
        UserContext.set(new AuthUser(1L, "ADMIN", java.util.List.of("review:content")));
        JobAuditService.ReindexResult expected = new JobAuditService.ReindexResult(5, 4, 1);
        when(jobAuditService.reindexVectors()).thenReturn(expected);

        Result<JobAuditService.ReindexResult> result = controller.reindexVectors();

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
        assertThat(result.data().total()).isEqualTo(5);
        assertThat(result.data().embedded()).isEqualTo(4);
        assertThat(result.data().failed()).isEqualTo(1);
        verify(jobAuditService).reindexVectors();
    }
}
