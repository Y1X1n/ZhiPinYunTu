package com.zhipinyuntu.company.controller;

import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.PublicApi;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.error.GlobalExceptionHandler;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.company.domain.CertStatus;
import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.dto.CompanyResponse;
import com.zhipinyuntu.company.dto.LogoUploadResponse;
import com.zhipinyuntu.company.dto.UpdateHomepageRequest;
import com.zhipinyuntu.company.service.CompanyFileService;
import com.zhipinyuntu.company.service.CompanyService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Method;
import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * CompanyController 单测（M8_CONTRACTS §2）：主页更新 / Logo 上传的 HR 角色守卫与委托，
 * 公开文件接口的 {@code @PublicApi}、Content-Type 与 Cache-Control 响应头。
 */
@ExtendWith(MockitoExtension.class)
class CompanyControllerTest {

    @Mock
    private CompanyService companyService;

    @Mock
    private CompanyFileService companyFileService;

    private CompanyController controller;

    @BeforeEach
    void setUp() {
        controller = new CompanyController(companyService, companyFileService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private static CompanyResponse approvedResponse() {
        OffsetDateTime now = OffsetDateTime.now();
        Company company = new Company(7L, 42L, "某某科技", "91310000XXXX", "互联网", "100-499人", "上海",
                "张江路1号", "简介", "/api/company/files/public/company/logo/a.png", List.of(),
                CertStatus.APPROVED, null, now, now, null, now, now, false, null, null);
        return CompanyResponse.from(company, "OWNER");
    }

    // ---- PUT /api/company/companies/mine/homepage ----

    @Test
    void updateHomepage_seekerOrAdmin_throws20003() {
        for (String role : new String[]{"SEEKER", "ADMIN"}) {
            UserContext.set(new AuthUser(42L, role));
            assertThatThrownBy(() -> controller.updateHomepage(
                    new UpdateHomepageRequest("新简介", null, null, null, null, null)))
                    .as("role %s", role)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        }
        verifyNoInteractions(companyService);
    }

    @Test
    void updateHomepage_withoutLogin_throws20001() {
        assertThatThrownBy(() -> controller.updateHomepage(
                new UpdateHomepageRequest("新简介", null, null, null, null, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
        verifyNoInteractions(companyService);
    }

    @Test
    void updateHomepage_hr_delegatesWithUidAndRequest() {
        UserContext.set(new AuthUser(42L, "HR"));
        UpdateHomepageRequest req = new UpdateHomepageRequest("新简介", null, "新地址", null, null, null);
        CompanyResponse expected = approvedResponse();
        when(companyService.updateHomepage(42L, req)).thenReturn(expected);

        Result<CompanyResponse> result = controller.updateHomepage(req);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
        verify(companyService).updateHomepage(42L, req);
    }

    // ---- POST /api/company/files/logo ----

    @Test
    void uploadLogo_seeker_throws20003() {
        UserContext.set(new AuthUser(5L, "SEEKER"));
        MockMultipartFile file = new MockMultipartFile("file", "logo.png", "image/png", new byte[]{1});

        assertThatThrownBy(() -> controller.uploadLogo(file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(companyFileService);
    }

    @Test
    void uploadLogo_withoutLogin_throws20001() {
        assertThatThrownBy(() -> controller.uploadLogo(null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
        verifyNoInteractions(companyFileService);
    }

    @Test
    void uploadLogo_hr_delegatesFile() {
        UserContext.set(new AuthUser(42L, "HR"));
        MockMultipartFile file = new MockMultipartFile("file", "logo.png", "image/png", new byte[]{1});
        LogoUploadResponse expected = new LogoUploadResponse("/api/company/files/public/company/logo/x.png");
        when(companyFileService.uploadLogo(file)).thenReturn(expected);

        Result<LogoUploadResponse> result = controller.uploadLogo(file);

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
        verify(companyFileService).uploadLogo(file);
    }

    // ---- GET /api/company/files/public/{*key} ----

    @Test
    void getPublicFile_isPublicApi() throws NoSuchMethodException {
        Method method = CompanyController.class.getMethod("getPublicFile", String.class);

        assertThat(method.isAnnotationPresent(PublicApi.class)).isTrue();
    }

    @Test
    void getPublicFile_returnsBytesWithContentTypeAndCacheControl() {
        byte[] bytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47};
        when(companyFileService.getPublicFile("/company/logo/a.png"))
                .thenReturn(new CompanyFileService.PublicFile(bytes, "image/png"));

        ResponseEntity<byte[]> response = controller.getPublicFile("/company/logo/a.png");

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType()).hasToString("image/png");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("public, max-age=86400");
        assertThat(response.getBody()).isEqualTo(bytes);
    }

    @Test
    void getPublicFile_notFound_propagatesBizException10002() {
        when(companyFileService.getPublicFile("/company/cert/a.pdf"))
                .thenThrow(new BizException(CommonErrorCode.PARAM_INVALID, "文件不存在"));

        assertThatThrownBy(() -> controller.getPublicFile("/company/cert/a.pdf"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10002);
                    assertThat(ex.getMessage()).isEqualTo("文件不存在");
                });
    }

    @Test
    void getPublicFile_mockMvc_wildcardKeyRouteReturnsImageWithCacheHeader() throws Exception {
        byte[] bytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47};
        when(companyFileService.getPublicFile("/company/logo/a.png"))
                .thenReturn(new CompanyFileService.PublicFile(bytes, "image/png"));
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mockMvc.perform(get("/api/company/files/public/company/logo/a.png"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("Cache-Control", "public, max-age=86400"))
                .andExpect(result -> assertThat(result.getResponse().getContentAsByteArray()).isEqualTo(bytes));
    }

    @Test
    void getPublicFile_mockMvc_invalidPrefixReturns10002Json() throws Exception {
        when(companyFileService.getPublicFile("/company/cert/a.pdf"))
                .thenThrow(new BizException(CommonErrorCode.PARAM_INVALID, "文件不存在"));
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mockMvc.perform(get("/api/company/files/public/company/cert/a.pdf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.message").value("文件不存在"));
    }

    @Test
    void updateHomepage_mockMvc_tooLongDescriptionReturns10002WithoutCallingService() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        String body = "{\"description\":\"" + "a".repeat(2001) + "\"}";

        mockMvc.perform(put("/api/company/companies/mine/homepage")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10002));
        verify(companyService, never()).updateHomepage(anyLong(), any());
    }
}
