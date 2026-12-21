package com.zhipinyuntu.job.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * RiskClient 单测（MockRestServiceServer）：风控规则解析成功（校验 {@code X-Internal-Token} 请求头）；
 * 非 2xx / 业务码非 0 / 结构非法 / 网络异常均降级返回 {@code Optional.empty()}（不阻塞提交）。
 */
class RiskClientTest {

    private static final String BASE_URL = "http://user.test";
    private static final String INTERNAL_TOKEN = "test-internal-token";
    private static final String PATH = "/api/user/internal/risk/sensitive-words";

    private MockRestServiceServer server;
    private RiskClient riskClient;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        riskClient = new RiskClient(builder.build(), new ObjectMapper(), INTERNAL_TOKEN);
    }

    @Test
    void fetchRules_success_parsesSwitchesAndWords() {
        server.expect(requestTo(BASE_URL + PATH))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-Internal-Token", INTERNAL_TOKEN))
                .andRespond(withSuccess("""
                        {"code":0,"message":"OK","data":{"sensitiveEnabled":true,"blockOnHigh":true,
                         "words":[{"word":"刷单兼职","category":"传销刷单","level":"HIGH"},
                                  {"word":"日结高薪","category":"虚假高薪","level":"medium"}]}}
                        """, MediaType.APPLICATION_JSON));

        var result = riskClient.fetchRules();

        assertThat(result).isPresent();
        assertThat(result.get().sensitiveEnabled()).isTrue();
        assertThat(result.get().blockOnHigh()).isTrue();
        assertThat(result.get().words()).hasSize(2);
        assertThat(result.get().words().get(0))
                .isEqualTo(new RiskClient.SensitiveWord("刷单兼职", "传销刷单", "HIGH"));
        assertThat(result.get().words().get(1).word()).isEqualTo("日结高薪");
        assertThat(result.get().words().get(1).level()).isEqualTo("MEDIUM");
        server.verify();
    }

    @Test
    void fetchRules_blankCategory_defaultsToDefaultCategory() {
        server.expect(requestTo(BASE_URL + PATH))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"sensitiveEnabled":false,"blockOnHigh":false,
                         "words":[{"word":"躺赚","category":"","level":"LOW"}]}}
                        """, MediaType.APPLICATION_JSON));

        var result = riskClient.fetchRules();

        assertThat(result).isPresent();
        assertThat(result.get().sensitiveEnabled()).isFalse();
        assertThat(result.get().blockOnHigh()).isFalse();
        assertThat(result.get().words()).containsExactly(
                new RiskClient.SensitiveWord("躺赚", RiskClient.DEFAULT_CATEGORY, "LOW"));
    }

    @Test
    void fetchRules_non2xx_degradesToEmpty() {
        server.expect(requestTo(BASE_URL + PATH))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":500,\"message\":\"服务异常\"}"));

        assertThat(riskClient.fetchRules()).isEmpty();
        server.verify();
    }

    @Test
    void fetchRules_businessErrorCode_degradeToEmpty() {
        server.expect(requestTo(BASE_URL + PATH))
                .andRespond(withSuccess("{\"code\":20003,\"message\":\"无权限\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        assertThat(riskClient.fetchRules()).isEmpty();
        server.verify();
    }

    @Test
    void fetchRules_nonJsonBody_degradesToEmpty() {
        server.expect(requestTo(BASE_URL + PATH))
                .andRespond(withSuccess("<html>bad gateway</html>", MediaType.TEXT_HTML));

        assertThat(riskClient.fetchRules()).isEmpty();
    }

    @Test
    void fetchRules_missingData_degradesToEmpty() {
        server.expect(requestTo(BASE_URL + PATH))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"OK\"}", MediaType.APPLICATION_JSON));

        assertThat(riskClient.fetchRules()).isEmpty();
    }

    @Test
    void fetchRules_wordsNotArray_degradesToEmpty() {
        server.expect(requestTo(BASE_URL + PATH))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"sensitiveEnabled":true,"blockOnHigh":false,"words":"刷单"}}
                        """, MediaType.APPLICATION_JSON));

        assertThat(riskClient.fetchRules()).isEmpty();
    }

    @Test
    void fetchRules_missingBooleanSwitch_degradesToEmpty() {
        server.expect(requestTo(BASE_URL + PATH))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"sensitiveEnabled":true,"words":[]}}
                        """, MediaType.APPLICATION_JSON));

        assertThat(riskClient.fetchRules()).isEmpty();
    }

    @Test
    void fetchRules_invalidWordItem_degradesToEmpty() {
        server.expect(requestTo(BASE_URL + PATH))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"sensitiveEnabled":true,"blockOnHigh":false,
                         "words":[{"word":"刷单兼职","category":"传销刷单","level":"EXTREME"}]}}
                        """, MediaType.APPLICATION_JSON));

        assertThat(riskClient.fetchRules()).isEmpty();
    }

    @Test
    void fetchRules_blankWord_degradesToEmpty() {
        server.expect(requestTo(BASE_URL + PATH))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"sensitiveEnabled":true,"blockOnHigh":false,
                         "words":[{"word":"  ","category":"传销刷单","level":"HIGH"}]}}
                        """, MediaType.APPLICATION_JSON));

        assertThat(riskClient.fetchRules()).isEmpty();
    }

    @Test
    void fetchRules_connectionFailure_degradesToEmpty() {
        server.expect(requestTo(BASE_URL + PATH))
                .andRespond(withException(new IOException("Connection refused")));

        assertThat(riskClient.fetchRules()).isEmpty();
    }
}
