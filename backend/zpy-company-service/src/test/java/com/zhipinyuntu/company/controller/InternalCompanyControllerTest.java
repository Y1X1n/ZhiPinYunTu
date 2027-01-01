package com.zhipinyuntu.company.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.auth.PublicApi;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.company.domain.CertStatus;
import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.dto.CompanyStatusResponse;
import com.zhipinyuntu.company.service.CompanyService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.bind.annotation.GetMapping;

import java.lang.reflect.Method;
import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * InternalCompanyController 单测（M6_CONTRACTS §3）：按 id 查询企业状态委托 service 并包装 {@code Result}、
 * 企业不存在透传 30003、不依赖登录态；类级标注 {@code @InternalApi}（由 {@code AuthInterceptor} 校验
 * {@code X-Internal-Token}，不要求 JWT；非 {@code @PublicApi}，不经网关对外暴露）。
 */
@ExtendWith(MockitoExtension.class)
class InternalCompanyControllerTest {

    private static final long COMPANY_ID = 7L;

    @Mock
    private CompanyService companyService;

    private InternalCompanyController controller;

    @BeforeEach
    void setUp() {
        controller = new InternalCompanyController(companyService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private static Company company(CertStatus status, boolean frozen) {
        OffsetDateTime now = OffsetDateTime.now();
        return new Company(COMPANY_ID, 42L, "某某科技", "91310000XXXX", "互联网", "100-499人", "上海",
                "张江路1号", "简介", null, List.of(), status, null, null, null, null, now, now,
                frozen, frozen ? now : null, frozen ? "验收测试" : null);
    }

    @Test
    void controller_isInternalApiNotPublicApi() {
        // AuthInterceptor：类级 @InternalApi → 校验 X-Internal-Token（方法级 / 类级任一即可）
        assertThat(InternalCompanyController.class.isAnnotationPresent(InternalApi.class)).isTrue();
        assertThat(InternalCompanyController.class.isAnnotationPresent(PublicApi.class)).isFalse();
    }

    @Test
    void getCompanyStatus_isGetMapping() throws NoSuchMethodException {
        Method method = InternalCompanyController.class.getMethod("getCompanyStatus", long.class);

        assertThat(method.isAnnotationPresent(GetMapping.class)).isTrue();
        assertThat(method.getAnnotation(GetMapping.class).value()).containsExactly("/companies/{id}");
        assertThat(method.isAnnotationPresent(PublicApi.class)).isFalse();
    }

    @Test
    void getCompanyStatus_delegatesToServiceAndWrapsResult() {
        CompanyStatusResponse expected = CompanyStatusResponse.from(company(CertStatus.APPROVED, true));
        when(companyService.getInternalStatus(COMPANY_ID)).thenReturn(expected);

        Result<CompanyStatusResponse> result = controller.getCompanyStatus(COMPANY_ID);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
        assertThat(result.data().frozen()).isTrue();
        assertThat(result.data().certStatus()).isEqualTo("APPROVED");
        verify(companyService).getInternalStatus(COMPANY_ID);
    }

    @Test
    void getCompanyStatus_notFound_propagates30003() {
        when(companyService.getInternalStatus(999L)).thenThrow(new BizException(30003, "企业资料不存在"));

        assertThatThrownBy(() -> controller.getCompanyStatus(999L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(30003));
    }

    @Test
    void getCompanyStatus_delegatesRawPathId() {
        // id 为路径 long 变量，原样透传 service（无额外用户输入）
        CompanyStatusResponse expected = CompanyStatusResponse.from(company(CertStatus.REVIEWING, false));
        when(companyService.getInternalStatus(123456L)).thenReturn(expected);

        Result<CompanyStatusResponse> result = controller.getCompanyStatus(123456L);

        assertThat(result.data()).isSameAs(expected);
        verify(companyService).getInternalStatus(123456L);
        verify(companyService, never()).getInternalStatus(COMPANY_ID);
    }

    @Test
    void getCompanyStatus_doesNotDependOnLoginContext() {
        // 内部接口不读 UserContext / 不做角色守卫：无登录态与带任意登录态均直接委托
        CompanyStatusResponse expected = CompanyStatusResponse.from(company(CertStatus.DRAFT, false));
        when(companyService.getInternalStatus(COMPANY_ID)).thenReturn(expected);

        Result<CompanyStatusResponse> anonymous = controller.getCompanyStatus(COMPANY_ID);
        UserContext.set(new AuthUser(1L, "SEEKER"));
        Result<CompanyStatusResponse> loggedIn = controller.getCompanyStatus(COMPANY_ID);

        assertThat(anonymous.code()).isZero();
        assertThat(loggedIn.code()).isZero();
        verify(companyService, times(2)).getInternalStatus(COMPANY_ID);
    }
}
