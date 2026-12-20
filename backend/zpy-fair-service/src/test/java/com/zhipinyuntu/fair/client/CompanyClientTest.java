package com.zhipinyuntu.fair.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * CompanyClient 单测：转发 Authorization 调用 company-service `/mine`，解析企业信息，
 * 空 data → empty，业务错误 / HTTP 异常 → 60003。
 */
class CompanyClientTest {

    private static final String BASE_URL = "http://company.test";

    private MockRestServiceServer server;
    private CompanyClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient restClient = builder.baseUrl(BASE_URL).build();
        client = new CompanyClient(restClient, new ObjectMapper());
    }

    @Test
    void fetchMine_forwardsAuthorization_andParsesCompanyInfo() {
        server.expect(requestTo(BASE_URL + "/api/company/companies/mine"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer hr-token"))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"ok\",\"data\":{\"id\":5,\"name\":\"某某科技\","
                        + "\"certStatus\":\"APPROVED\"}}", MediaType.APPLICATION_JSON));

        Optional<CompanyClient.CompanyInfo> company = client.fetchMine("Bearer hr-token");

        assertThat(company).isPresent();
        assertThat(company.get().id()).isEqualTo(5L);
        assertThat(company.get().name()).isEqualTo("某某科技");
        assertThat(company.get().certStatus()).isEqualTo("APPROVED");
        server.verify();
    }

    @Test
    void fetchMine_nullData_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/company/companies/mine"))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"ok\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.fetchMine("Bearer hr-token")).isEmpty();
        server.verify();
    }

    @Test
    void fetchMine_blankAuthorization_returnsEmptyWithoutCallingDownstream() {
        assertThat(client.fetchMine(null)).isEmpty();
        assertThat(client.fetchMine("  ")).isEmpty();
        server.verify();
    }

    @Test
    void fetchMine_businessError_throws60003() {
        server.expect(requestTo(BASE_URL + "/api/company/companies/mine"))
                .andRespond(withSuccess("{\"code\":20003,\"message\":\"无权限访问\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.fetchMine("Bearer hr-token"))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(CommonErrorCode.SERVICE_UNAVAILABLE.code()));
    }

    @Test
    void fetchMine_httpError_throws60003() {
        server.expect(requestTo(BASE_URL + "/api/company/companies/mine"))
                .andRespond(withServerError());

        assertThatThrownBy(() -> client.fetchMine("Bearer hr-token"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }
}
