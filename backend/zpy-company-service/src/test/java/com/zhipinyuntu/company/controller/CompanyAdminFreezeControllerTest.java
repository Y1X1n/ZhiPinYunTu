package com.zhipinyuntu.company.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.company.domain.CertStatus;
import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.dto.CompanyResponse;
import com.zhipinyuntu.company.dto.FreezeRequest;
import com.zhipinyuntu.company.service.CompanyFreezeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * CompanyAdminFreezeController 单测（M6_CONTRACTS §3）：ADMIN 角色守卫（非 ADMIN → 20003、未登录 → 20001）、
 * 委托 service 并透传可选冻结原因 / 公司 id。
 */
@ExtendWith(MockitoExtension.class)
class CompanyAdminFreezeControllerTest {

    @Mock
    private CompanyFreezeService companyFreezeService;

    private CompanyAdminFreezeController controller;

    @BeforeEach
    void setUp() {
        controller = new CompanyAdminFreezeController(companyFreezeService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private static CompanyResponse response(boolean frozen) {
        OffsetDateTime now = OffsetDateTime.now();
        Company company = new Company(7L, 42L, "某某科技", "91310000XXXX", "互联网", "100-499人", "上海",
                "张江路1号", "简介", null, List.of(), CertStatus.APPROVED, null, now, now, null, now, now,
                frozen, frozen ? now : null, frozen ? "验收测试" : null);
        return CompanyResponse.from(company);
    }

    @Test
    void freeze_nonAdmin_throws20003() {
        for (String role : new String[]{"HR", "SEEKER"}) {
            UserContext.set(new AuthUser(42L, role));
            assertThatThrownBy(() -> controller.freeze(7L, new FreezeRequest("验收测试")))
                    .as("role %s", role)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
            assertThatThrownBy(() -> controller.unfreeze(7L))
                    .as("role %s", role)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        }
        verifyNoInteractions(companyFreezeService);
    }

    @Test
    void freeze_withoutLogin_throws20001() {
        assertThatThrownBy(() -> controller.freeze(7L, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
        assertThatThrownBy(() -> controller.unfreeze(7L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
        verifyNoInteractions(companyFreezeService);
    }

    @Test
    void freeze_admin_delegatesReason() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        CompanyResponse expected = response(true);
        when(companyFreezeService.freeze(7L, "验收测试")).thenReturn(expected);

        Result<CompanyResponse> result = controller.freeze(7L, new FreezeRequest("验收测试"));

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
        verify(companyFreezeService).freeze(7L, "验收测试");
    }

    @Test
    void freeze_adminWithoutBody_delegatesNullReason() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        CompanyResponse expected = response(true);
        when(companyFreezeService.freeze(7L, null)).thenReturn(expected);

        Result<CompanyResponse> result = controller.freeze(7L, null);

        assertThat(result.data()).isSameAs(expected);
        verify(companyFreezeService).freeze(7L, null);
    }

    @Test
    void unfreeze_admin_delegatesCompanyId() {
        UserContext.set(new AuthUser(1L, "ADMIN"));
        CompanyResponse expected = response(false);
        when(companyFreezeService.unfreeze(7L)).thenReturn(expected);

        Result<CompanyResponse> result = controller.unfreeze(7L);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
        verify(companyFreezeService).unfreeze(7L);
    }

    @Test
    void freezeAndUnfreeze_adminWithoutAuditCompanyPermission_throws20003WithMessage() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("fair:manage", "log:view")));

        assertThatThrownBy(() -> controller.freeze(7L, new FreezeRequest("验收测试")))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20003);
                    assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
                });
        assertThatThrownBy(() -> controller.unfreeze(7L))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(20003);
                    assertThat(ex.getMessage()).isEqualTo("无权限访问该功能");
                });
        verifyNoInteractions(companyFreezeService);
    }

    @Test
    void freeze_adminWithAuditCompanyPermission_delegatesReason() {
        UserContext.set(new AuthUser(1L, "ADMIN", List.of("audit:company")));
        CompanyResponse expected = response(true);
        when(companyFreezeService.freeze(7L, "验收测试")).thenReturn(expected);

        Result<CompanyResponse> result = controller.freeze(7L, new FreezeRequest("验收测试"));

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
        verify(companyFreezeService).freeze(7L, "验收测试");
    }
}
