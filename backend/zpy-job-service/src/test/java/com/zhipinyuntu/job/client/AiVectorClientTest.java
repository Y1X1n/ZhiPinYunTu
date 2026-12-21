package com.zhipinyuntu.job.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * AiVectorClient 单测（M8_CONTRACTS §5.3 / §11.2）：embed 文本格式与 description 1500 截断、请求体字段、
 * recommend 解析顺序与去重、非 2xx / 业务失败 / 异常全部降级（false / void / 空列表）。
 */
class AiVectorClientTest {

    private static final String BASE_URL = "http://ai.test";
    private static final String INTERNAL_TOKEN = "test-internal-token";
    private static final long JOB_ID = 1001L;

    private MockRestServiceServer server;
    private AiVectorClient client;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new AiVectorClient(builder.build(), objectMapper, INTERNAL_TOKEN);
    }

    private Job job(String description) {
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 21, 10, 0, 0, 0, OffsetDateTime.now().getOffset());
        JsonNode profile;
        try {
            profile = objectMapper.readTree("{\"skills\":[\"Java\",\"Spring Boot\"],\"dimensions\":[]}");
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        return new Job(JOB_ID, 42L, 7L, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, description, profile, JobStatus.PUBLISHED,
                null, null, null, 10, 3, 1, now, now);
    }

    // ------------------------------------------------------------------ buildJobText / embed

    @Test
    void buildJobText_matchesContractFormat() {
        String text = AiVectorClient.buildJobText(job("负责后端开发"));

        assertThat(text).isEqualTo("Java后端开发工程师\n技术 上海 3-5年 本科\nJava,Spring Boot\n负责后端开发");
    }

    @Test
    void buildJobText_truncatesDescriptionAt1500() {
        String description = "a".repeat(1600);
        String text = AiVectorClient.buildJobText(job(description));

        String[] lines = text.split("\n", -1);
        assertThat(lines).hasSize(4);
        assertThat(lines[3]).hasSize(1500);
        assertThat(text).doesNotContain("a".repeat(1501));
    }

    @Test
    void buildJobText_handlesNullFields() {
        OffsetDateTime now = OffsetDateTime.now();
        Job job = new Job(JOB_ID, 42L, 7L, "某某科技", "标题", null, null, null,
                null, null, true, null, null, null, null, null, JobStatus.DRAFT, null, null, null,
                0, 0, 0, now, now);

        assertThat(AiVectorClient.buildJobText(job)).isEqualTo("标题\n   \n\n");
    }

    @Test
    void embedJob_success_sendsContractBodyAndReturnsTrue() {
        server.expect(requestTo(BASE_URL + "/api/ai/matching/embed"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Internal-Token", INTERNAL_TOKEN))
                .andExpect(content().json("""
                        {"items":[{"id":"1001","type":"JOB",
                          "text":"Java后端开发工程师\\n技术 上海 3-5年 本科\\nJava,Spring Boot\\n负责后端开发",
                          "city":"上海","category":"技术","status":"PUBLISHED"}]}
                        """))
                .andRespond(withSuccess("""
                        {"provider":"local","model":"bge-small-zh-v1.5","dimension":512,"count":1,"ids":["1001"]}
                        """, MediaType.APPLICATION_JSON));

        boolean result = client.embedJob(job("负责后端开发"));

        assertThat(result).isTrue();
        server.verify();
    }

    @Test
    void embedJob_non2xx_returnsFalseSwallowed() {
        server.expect(requestTo(BASE_URL + "/api/ai/matching/embed"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                        .body("{\"code\":\"EMBEDDING_NOT_CONFIGURED\"}"));

        assertThat(client.embedJob(job("负责后端开发"))).isFalse();
    }

    @Test
    void embedJob_businessFailureCode_returnsFalse() {
        server.expect(requestTo(BASE_URL + "/api/ai/matching/embed"))
                .andRespond(withSuccess("{\"code\":\"MILVUS_UNAVAILABLE\",\"message\":\"向量检索服务暂不可用\"}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.embedJob(job("负责后端开发"))).isFalse();
    }

    @Test
    void embedJob_nullJob_returnsFalseWithoutHttpCall() {
        assertThat(client.embedJob(null)).isFalse();
        server.verify();
    }

    // ------------------------------------------------------------------ remove

    @Test
    void removeJob_sendsContractBody() {
        server.expect(requestTo(BASE_URL + "/api/ai/matching/embed/remove"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Internal-Token", INTERNAL_TOKEN))
                .andExpect(content().json("{\"type\":\"JOB\",\"ids\":[\"1001\"]}"))
                .andRespond(withSuccess("{\"deleted\":1}", MediaType.APPLICATION_JSON));

        client.removeJob(JOB_ID);

        server.verify();
    }

    @Test
    void removeJob_failure_isSwallowed() {
        server.expect(requestTo(BASE_URL + "/api/ai/matching/embed/remove"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatCode(() -> client.removeJob(JOB_ID)).doesNotThrowAnyException();
    }

    // ------------------------------------------------------------------ recommend

    @Test
    void recommendJobs_success_parsesIdsInOrderAndDeduplicates() {
        server.expect(requestTo(BASE_URL + "/api/ai/matching/recommend"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Internal-Token", INTERNAL_TOKEN))
                .andExpect(content().json("""
                        {"sourceType":"RESUME","queryId":"resume-1","queryText":"Java 后端","targetType":"JOB",
                         "topK":6,"city":"上海"}
                        """))
                .andRespond(withSuccess("""
                        {"targetType":"JOB","queryMode":"ID","items":[
                          {"id":"102","score":0.91,"city":"上海","category":"技术"},
                          {"id":"101","score":0.85,"city":"上海","category":"技术"},
                          {"id":"bad","score":0.8},
                          {"id":103,"score":0.7},
                          {"id":"102","score":0.5}
                        ]}
                        """, MediaType.APPLICATION_JSON));

        var ids = client.recommendJobs("resume-1", "Java 后端", "上海", 6);

        assertThat(ids).containsExactly(102L, 101L, 103L);
        server.verify();
    }

    @Test
    void recommendJobs_omitsBlankOptionalFields() throws Exception {
        AtomicReference<MockClientHttpRequest> captured = new AtomicReference<>();
        server.expect(requestTo(BASE_URL + "/api/ai/matching/recommend"))
                .andExpect(request -> captured.set((MockClientHttpRequest) request))
                .andRespond(withSuccess("{\"targetType\":\"JOB\",\"queryMode\":\"TEXT\",\"items\":[]}",
                        MediaType.APPLICATION_JSON));

        client.recommendJobs(null, "Java 后端", null, null);

        JsonNode body = objectMapper.readTree(captured.get().getBodyAsBytes());
        assertThat(body.path("sourceType").asText()).isEqualTo("RESUME");
        assertThat(body.path("targetType").asText()).isEqualTo("JOB");
        assertThat(body.path("queryText").asText()).isEqualTo("Java 后端");
        assertThat(body.has("queryId")).isFalse();
        assertThat(body.has("city")).isFalse();
        assertThat(body.has("topK")).isFalse();
    }

    @Test
    void recommendJobs_non2xx_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/ai/matching/recommend"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                        .body("{\"code\":\"MILVUS_UNAVAILABLE\"}"));

        assertThat(client.recommendJobs("resume-1", "text", "上海", 6)).isEmpty();
    }

    @Test
    void recommendJobs_ioException_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/ai/matching/recommend"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                        .withException(new IOException("connection refused")));

        assertThat(client.recommendJobs("resume-1", "text", "上海", 6)).isEmpty();
    }

    @Test
    void recommendJobs_errorEnvelopeOrMissingItems_returnsEmpty() {
        server.expect(requestTo(BASE_URL + "/api/ai/matching/recommend"))
                .andRespond(withSuccess("{\"code\":\"MILVUS_UNAVAILABLE\",\"message\":\"向量检索服务暂不可用\"}",
                        MediaType.APPLICATION_JSON));
        assertThat(client.recommendJobs("resume-1", "text", "上海", 6)).isEmpty();

        server.reset();
        server.expect(requestTo(BASE_URL + "/api/ai/matching/recommend"))
                .andRespond(withSuccess("{\"targetType\":\"JOB\",\"queryMode\":\"NONE\",\"items\":[]}",
                        MediaType.APPLICATION_JSON));
        assertThat(client.recommendJobs("resume-1", "text", "上海", 6)).isEmpty();
    }
}
