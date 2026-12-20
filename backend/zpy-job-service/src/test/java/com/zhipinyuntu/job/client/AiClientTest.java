package com.zhipinyuntu.job.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * AiClient 单测（MockRestServiceServer）：AI-JOB-01 成功 / 结构不完整 / 上游 5xx 映射 40013；
 * AI-CRC-01 成功解析 riskLevel/hitItems/summary、失败 / 缺 riskLevel 返回 empty（降级人工审核）。
 */
class AiClientTest {

    private static final String BASE_URL = "http://ai.test";

    private MockRestServiceServer server;
    private AiClient aiClient;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient client = builder.build();
        aiClient = new AiClient(client, client, new ObjectMapper());
    }

    private static AiClient.GeneratePrompt prompt() {
        return new AiClient.GeneratePrompt("Java后端开发工程师", "技术", "上海", "FULL_TIME", 15000, 25000,
                "3-5年", "本科", 2, "某某科技", "互联网");
    }

    @Test
    void generate_success_returnsDescriptionAndProfile() {
        server.expect(requestTo(BASE_URL + "/api/ai/job/generate"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"description":"岗位职责：负责后端服务开发","profile":{"skills":["Java","Spring Boot"],
                         "dimensions":[{"name":"Java 基础","weight":0.4,"requirement":"熟悉 JVM"}],"summary":"后端岗位"}}
                        """, MediaType.APPLICATION_JSON));

        AiClient.JobGenerateResult result = aiClient.generate(prompt());

        assertThat(result.description()).isEqualTo("岗位职责：负责后端服务开发");
        assertThat(result.profile().path("skills").get(0).asText()).isEqualTo("Java");
        assertThat(result.profile().path("dimensions").get(0).path("weight").asDouble()).isEqualTo(0.4);
        server.verify();
    }

    @Test
    void generate_blankDescription_throws40013() {
        server.expect(requestTo(BASE_URL + "/api/ai/job/generate"))
                .andRespond(withSuccess("{\"description\":\"  \",\"profile\":{\"skills\":[\"Java\"]}}",
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> aiClient.generate(prompt()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40013));
    }

    @Test
    void generate_missingProfile_throws40013() {
        server.expect(requestTo(BASE_URL + "/api/ai/job/generate"))
                .andRespond(withSuccess("{\"description\":\"JD\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> aiClient.generate(prompt()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40013));
    }

    @Test
    void generate_upstream502_throws40013() {
        server.expect(requestTo(BASE_URL + "/api/ai/job/generate"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"AI_UPSTREAM_ERROR\",\"message\":\"上游失败\"}"));

        assertThatThrownBy(() -> aiClient.generate(prompt()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40013));
    }

    @Test
    void checkCompliance_success_returnsRiskLevelHitItemsAndSummary() {
        server.expect(requestTo(BASE_URL + "/api/ai/compliance/check"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"riskLevel":"HIGH","hitItems":[{"category":"歧视性表述","keyword":"限男性","reason":"性别歧视"}],
                         "summary":"存在高风险表述"}
                        """, MediaType.APPLICATION_JSON));

        var result = aiClient.checkCompliance("Java后端开发工程师", "限男性，负责后端开发", "某某科技");

        assertThat(result).isPresent();
        assertThat(result.get().riskLevel()).isEqualTo("HIGH");
        assertThat(result.get().hitItems()).hasSize(1);
        assertThat(result.get().hitItems().get(0).path("keyword").asText()).isEqualTo("限男性");
        assertThat(result.get().summary()).isEqualTo("存在高风险表述");
        server.verify();
    }

    @Test
    void checkCompliance_upstreamTimeout_returnsEmptyForDegrade() {
        server.expect(requestTo(BASE_URL + "/api/ai/compliance/check"))
                .andRespond(withStatus(HttpStatus.GATEWAY_TIMEOUT).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"AI_TIMEOUT\",\"message\":\"超时\"}"));

        assertThat(aiClient.checkCompliance("职位", "描述", "公司")).isEmpty();
    }

    @Test
    void checkCompliance_missingRiskLevel_returnsEmptyForDegrade() {
        server.expect(requestTo(BASE_URL + "/api/ai/compliance/check"))
                .andRespond(withSuccess("{\"hitItems\":[],\"summary\":\"\"}", MediaType.APPLICATION_JSON));

        assertThat(aiClient.checkCompliance("职位", "描述", "公司")).isEmpty();
    }

    @Test
    void checkCompliance_nonArrayHitItems_normalizedToEmptyArray() {
        server.expect(requestTo(BASE_URL + "/api/ai/compliance/check"))
                .andRespond(withSuccess("{\"riskLevel\":\"LOW\",\"hitItems\":null,\"summary\":\"合规\"}",
                        MediaType.APPLICATION_JSON));

        var result = aiClient.checkCompliance("职位", "正常描述", "公司");

        assertThat(result).isPresent();
        assertThat(result.get().riskLevel()).isEqualTo("LOW");
        assertThat(result.get().hitItems().isArray()).isTrue();
        assertThat(result.get().hitItems()).isEmpty();
    }
}
