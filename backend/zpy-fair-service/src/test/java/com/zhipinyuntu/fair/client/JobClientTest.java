package com.zhipinyuntu.fair.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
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
 * JobClient 单测：携带 X-Internal-Token 调用 job-service 内部快照接口，解析快照字段；
 * 40010 职位不存在 → empty；业务错误 / HTTP 异常 → 60003。
 */
class JobClientTest {

    private static final String BASE_URL = "http://job.test";
    private static final String INTERNAL_TOKEN = "test-internal-token";

    private MockRestServiceServer server;
    private JobClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient restClient = builder.baseUrl(BASE_URL).build();
        client = new JobClient(restClient, new ObjectMapper(), INTERNAL_TOKEN);
    }

    @Test
    void fetchSnapshot_sendsInternalToken_andParsesSnapshot() {
        String body = "{\"code\":0,\"message\":\"ok\",\"data\":{\"id\":501,\"hrUserId\":10,\"companyId\":20,"
                + "\"companyName\":\"某某科技\",\"title\":\"Java 后端工程师\",\"description\":\"...\","
                + "\"profile\":{\"skills\":[]},\"city\":\"上海\",\"category\":\"技术\",\"workType\":\"FULL_TIME\","
                + "\"salaryMin\":15000,\"salaryMax\":25000,\"salaryNegotiable\":false,"
                + "\"experience\":\"3-5年\",\"education\":\"本科\",\"status\":\"PUBLISHED\"}}";
        server.expect(requestTo(BASE_URL + "/api/job/internal/jobs/501"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(AuthInterceptor.INTERNAL_TOKEN_HEADER, INTERNAL_TOKEN))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        Optional<JobClient.JobSnapshot> result = client.fetchSnapshot(501L);

        assertThat(result).isPresent();
        JobClient.JobSnapshot job = result.get();
        assertThat(job.id()).isEqualTo(501L);
        assertThat(job.hrUserId()).isEqualTo(10L);
        assertThat(job.companyId()).isEqualTo(20L);
        assertThat(job.companyName()).isEqualTo("某某科技");
        assertThat(job.title()).isEqualTo("Java 后端工程师");
        assertThat(job.status()).isEqualTo("PUBLISHED");
        assertThat(job.city()).isEqualTo("上海");
        assertThat(job.category()).isEqualTo("技术");
        assertThat(job.workType()).isEqualTo("FULL_TIME");
        assertThat(job.salaryMin()).isEqualTo(15000);
        assertThat(job.salaryMax()).isEqualTo(25000);
        assertThat(job.salaryNegotiable()).isFalse();
        assertThat(job.experience()).isEqualTo("3-5年");
        assertThat(job.education()).isEqualTo("本科");
        server.verify();
    }

    @Test
    void fetchSnapshot_jobNotFoundCode40010_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/job/internal/jobs/999"))
                .andRespond(withSuccess("{\"code\":40010,\"message\":\"职位不存在\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.fetchSnapshot(999L)).isEmpty();
        server.verify();
    }

    @Test
    void fetchSnapshot_businessError_throws60003() {
        server.expect(requestTo(BASE_URL + "/api/job/internal/jobs/501"))
                .andRespond(withSuccess("{\"code\":20003,\"message\":\"无权限访问\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.fetchSnapshot(501L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }

    @Test
    void fetchSnapshot_httpError_throws60003() {
        server.expect(requestTo(BASE_URL + "/api/job/internal/jobs/501"))
                .andRespond(withServerError());

        assertThatThrownBy(() -> client.fetchSnapshot(501L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }
}
