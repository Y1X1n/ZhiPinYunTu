package com.zhipinyuntu.job.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * CompanyClient 单测（MockRestServiceServer）：
 * {@code fetchCompanyStatus} 按企业 id 反查——带 {@code X-Internal-Token}（不转发 Authorization）、映射
 * {@code {id, name, industry, certStatus, frozen}}（name / industry 缺失为 null）、企业不存在（30003 / data=null）
 * 返回 {@code Optional.empty()}、连接异常 / 非 2xx / 其它业务码 / 非 JSON → 60003；
 * {@code fetchMine} 原样转发 Authorization 且不带内部 Token、{@code data=null} 返回空。
 */
class CompanyClientTest {

    private static final String BASE_URL = "http://company.test";
    private static final String INTERNAL_TOKEN = "test-internal-token";
    private static final String STATUS_PATH = "/api/company/internal/companies/7";
    private static final String MINE_PATH = "/api/company/companies/mine";

    private MockRestServiceServer server;
    private CompanyClient companyClient;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        companyClient = new CompanyClient(builder.build(), new ObjectMapper(), INTERNAL_TOKEN);
    }

    // ------------------------------------------------------------------ fetchCompanyStatus

    @Test
    void fetchCompanyStatus_success_sendsInternalTokenAndMapsFields() {
        server.expect(requestTo(BASE_URL + STATUS_PATH))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(AuthInterceptor.INTERNAL_TOKEN_HEADER, INTERNAL_TOKEN))
                .andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
                .andRespond(withSuccess("""
                        {"code":0,"message":"ok","data":{"id":7,"name":"某某科技","industry":"互联网",
                         "certStatus":"APPROVED","frozen":true}}
                        """, MediaType.APPLICATION_JSON));

        Optional<CompanyClient.CompanyInfo> result = companyClient.fetchCompanyStatus(7L);

        assertThat(result).isPresent();
        assertThat(result.get()).isEqualTo(
                new CompanyClient.CompanyInfo(7L, "某某科技", "互联网", "APPROVED", true));
        server.verify();
    }

    @Test
    void fetchCompanyStatus_missingNameAndIndustry_mapsToNullAndNotFrozen() {
        server.expect(requestTo(BASE_URL + STATUS_PATH))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"id":7,"certStatus":"REVIEWING","frozen":false}}
                        """, MediaType.APPLICATION_JSON));

        Optional<CompanyClient.CompanyInfo> result = companyClient.fetchCompanyStatus(7L);

        assertThat(result).isPresent();
        assertThat(result.get()).isEqualTo(
                new CompanyClient.CompanyInfo(7L, null, null, "REVIEWING", false));
    }

    @Test
    void fetchCompanyStatus_companyNotFoundBusinessCode_returnsEmpty() {
        server.expect(requestTo(BASE_URL + STATUS_PATH))
                .andRespond(withSuccess("{\"code\":30003,\"message\":\"企业资料不存在\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(companyClient.fetchCompanyStatus(7L)).isEmpty();
        server.verify();
    }

    @Test
    void fetchCompanyStatus_nullData_returnsEmpty() {
        server.expect(requestTo(BASE_URL + STATUS_PATH))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"ok\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(companyClient.fetchCompanyStatus(7L)).isEmpty();
        server.verify();
    }

    @Test
    void fetchCompanyStatus_otherBusinessErrorCode_throws60003() {
        server.expect(requestTo(BASE_URL + STATUS_PATH))
                .andRespond(withSuccess("{\"code\":20003,\"message\":\"无权限\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> companyClient.fetchCompanyStatus(7L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
        server.verify();
    }

    @Test
    void fetchCompanyStatus_httpForbidden_throws60003() {
        // 内部 Token 不匹配时 company-service AuthInterceptor 返回 HTTP 403 + 20003
        server.expect(requestTo(BASE_URL + STATUS_PATH))
                .andRespond(withStatus(HttpStatus.FORBIDDEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":20003,\"message\":\"无权限访问\"}"));

        assertThatThrownBy(() -> companyClient.fetchCompanyStatus(7L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
        server.verify();
    }

    @Test
    void fetchCompanyStatus_http404_throws60003() {
        // HTTP 级 404（如端点未部署）属服务异常，不按「企业不存在」降级
        server.expect(requestTo(BASE_URL + STATUS_PATH))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":404,\"message\":\"Not Found\"}"));

        assertThatThrownBy(() -> companyClient.fetchCompanyStatus(7L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
        server.verify();
    }

    @Test
    void fetchCompanyStatus_connectionFailure_throws60003() {
        server.expect(requestTo(BASE_URL + STATUS_PATH))
                .andRespond(withException(new IOException("Connection refused")));

        assertThatThrownBy(() -> companyClient.fetchCompanyStatus(7L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }

    @Test
    void fetchCompanyStatus_nonJsonBody_throws60003() {
        server.expect(requestTo(BASE_URL + STATUS_PATH))
                .andRespond(withSuccess("<html>bad gateway</html>", MediaType.TEXT_HTML));

        assertThatThrownBy(() -> companyClient.fetchCompanyStatus(7L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }

    @Test
    void fetchCompanyStatus_usesPathVariableForCompanyId() {
        server.expect(requestTo(BASE_URL + "/api/company/internal/companies/123456"))
                .andRespond(withSuccess("{\"code\":30003,\"message\":\"企业资料不存在\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(companyClient.fetchCompanyStatus(123456L)).isEmpty();
        server.verify();
    }

    // ------------------------------------------------------------------ fetchMine（回归）

    @Test
    void fetchMine_forwardsAuthorizationWithoutInternalToken() {
        server.expect(requestTo(BASE_URL + MINE_PATH))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer hr-token"))
                .andExpect(headerDoesNotExist(AuthInterceptor.INTERNAL_TOKEN_HEADER))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"id":7,"name":"某某科技","industry":"互联网",
                         "certStatus":"APPROVED","frozen":false,"myRole":"MEMBER"}}
                        """, MediaType.APPLICATION_JSON));

        Optional<CompanyClient.CompanyInfo> result = companyClient.fetchMine("Bearer hr-token");

        assertThat(result).isPresent();
        assertThat(result.get()).isEqualTo(
                new CompanyClient.CompanyInfo(7L, "某某科技", "互联网", "APPROVED", false));
        server.verify();
    }

    @Test
    void fetchMine_nullData_returnsEmpty() {
        server.expect(requestTo(BASE_URL + MINE_PATH))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"ok\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(companyClient.fetchMine("Bearer hr-token")).isEmpty();
    }

    @Test
    void fetchMine_blankAuthorization_returnsEmptyWithoutRequest() {
        assertThat(companyClient.fetchMine(null)).isEmpty();
        assertThat(companyClient.fetchMine("   ")).isEmpty();
        server.verify();
    }
}
