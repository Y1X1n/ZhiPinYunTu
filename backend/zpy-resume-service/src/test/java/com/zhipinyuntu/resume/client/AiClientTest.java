package com.zhipinyuntu.resume.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.resume.domain.Education;
import com.zhipinyuntu.resume.domain.Experience;
import com.zhipinyuntu.resume.domain.Intent;
import com.zhipinyuntu.resume.domain.Project;
import com.zhipinyuntu.resume.domain.ResumeDocument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AiClient 单测（本地 HttpServer 桩）：诊断 / 附件解析请求格式与响应解析、失败映射（41003 / 41004）；
 * M8 §6：简历向量写入 / 移除 / 推荐请求格式与解析、文本截断、各种失败吞掉返回空 / void。
 */
class AiClientTest {

    private static final String INTERNAL_TOKEN = "test-internal-token";

    private HttpServer server;
    private AiClient aiClient;
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastContentType = new AtomicReference<>();
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastInternalToken = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        aiClient = new AiClient(baseUrl, INTERNAL_TOKEN);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private void respond(String path, int status, String json) {
        server.createContext(path, exchange -> {
            lastPath.set(exchange.getRequestURI().getPath());
            lastContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            lastInternalToken.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    @Test
    void diagnose_success_returnsDiagnosisMap() {
        respond("/api/ai/resume/diagnose", 200,
                "{\"completenessScore\":80,\"issues\":[],\"suggestions\":[],\"matchAdvice\":\"ok\",\"summary\":\"good\"}");

        Map<String, Object> result = aiClient.diagnose(Map.of("basic", Map.of("name", "张三")));

        assertThat(result).containsEntry("completenessScore", 80);
        assertThat(lastPath.get()).isEqualTo("/api/ai/resume/diagnose");
        assertThat(lastContentType.get()).startsWith("application/json");
        assertThat(lastBody.get()).contains("\"resume\"").contains("张三");
    }

    @Test
    void diagnose_invalidResponse_throws41003() {
        respond("/api/ai/resume/diagnose", 200, "{\"unexpected\":true}");
        assertThatThrownBy(() -> aiClient.diagnose(Map.of()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41003));
    }

    @Test
    void diagnose_upstream502_throws41003() {
        respond("/api/ai/resume/diagnose", 502,
                "{\"code\":\"AI_UPSTREAM_ERROR\",\"message\":\"upstream\",\"requirement\":\"AI-PRS-02\"}");
        assertThatThrownBy(() -> aiClient.diagnose(Map.of()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41003));
    }

    @Test
    void parse_success_sendsMultipartAndReturnsParsed() {
        respond("/api/ai/resume/parse", 200,
                "{\"parsed\":{\"basic\":{\"name\":\"张三\"},\"skills\":[\"Java\"]}}");

        Map<String, Object> parsed = aiClient.parseResume(new byte[]{'P', 'K', 3, 4}, "resume.docx", "trace-1");

        assertThat(parsed).containsKey("basic");
        @SuppressWarnings("unchecked")
        Map<String, Object> basic = (Map<String, Object>) parsed.get("basic");
        assertThat(basic).containsEntry("name", "张三");
        assertThat(lastPath.get()).isEqualTo("/api/ai/resume/parse");
        assertThat(lastContentType.get()).startsWith("multipart/form-data");
        assertThat(lastBody.get())
                .contains("name=\"file\"")
                .contains("filename=\"resume.docx\"")
                .contains("name=\"traceId\"")
                .contains("trace-1");
    }

    @Test
    void parse_422_throws41004() {
        respond("/api/ai/resume/parse", 422,
                "{\"code\":\"RESUME_PARSE_FAILED\",\"message\":\"非简历\",\"requirement\":\"AI-PRS-01\"}");
        assertThatThrownBy(() -> aiClient.parseResume(new byte[]{1, 2}, "resume.doc", null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41004));
    }

    @Test
    void parse_missingParsed_throws41004() {
        respond("/api/ai/resume/parse", 200, "{\"other\":{}}");
        assertThatThrownBy(() -> aiClient.parseResume(new byte[]{1, 2}, "resume.pdf", null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41004));
    }

    @Test
    void unreachableAiService_mapsTo41003And41004() {
        AiClient down = new AiClient("http://127.0.0.1:1", INTERNAL_TOKEN);
        assertThatThrownBy(() -> down.diagnose(Map.of()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41003));
        assertThatThrownBy(() -> down.parseResume(new byte[]{1}, "resume.pdf", null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41004));
    }

    @Test
    void diagnose_utf8ChineseBody_preserved() {
        respond("/api/ai/resume/diagnose", 200, "{\"completenessScore\":1}");
        aiClient.diagnose(Map.of("selfEvaluation", "中文评价"));
        assertThat(lastBody.get()).contains("中文评价");
    }

    // ---- M8 §6 / §11.2：简历向量同步与召回 ----

    private static ResumeDocument resumeDoc(String id, String visibility) {
        ResumeDocument d = new ResumeDocument();
        d.setId(id);
        d.setUserId(11L);
        d.setVisibility(visibility);
        d.setSkills(List.of("Java", "Spring Boot"));
        d.setIntent(new Intent("上海", "Java开发", 15000, 25000, "FULL_TIME"));
        d.setSelfEvaluation("五年后端开发经验");
        d.setExperiences(List.of(new Experience("某公司", "高级工程师", "2020-07", "2023-06", "负责交易系统")));
        d.setProjects(List.of(new Project("网关项目", "负责人", "2021-01", "2021-12", "统一鉴权网关")));
        d.setEducations(List.of(new Education("某大学", "计算机", "本科", "2016-09", "2020-06")));
        return d;
    }

    @Test
    void embedResume_postsResumeItemWithTextAndMetadata() throws Exception {
        respond("/api/ai/matching/embed", 200,
                "{\"provider\":\"local\",\"model\":\"bge-small-zh-v1.5\",\"dimension\":512,\"count\":1,\"ids\":[\"res-1\"]}");

        aiClient.embedResume(resumeDoc("res-1", "OPEN_TO_RECOMMEND"));

        assertThat(lastPath.get()).isEqualTo("/api/ai/matching/embed");
        assertThat(lastContentType.get()).startsWith("application/json");
        assertThat(lastInternalToken.get()).isEqualTo(INTERNAL_TOKEN);
        JsonNode root = new ObjectMapper().readTree(lastBody.get());
        JsonNode item = root.get("items").get(0);
        assertThat(item.get("id").asText()).isEqualTo("res-1");
        assertThat(item.get("type").asText()).isEqualTo("RESUME");
        assertThat(item.get("city").asText()).isEqualTo("上海");
        assertThat(item.get("category").asText()).isEqualTo("Java开发");
        assertThat(item.get("visibility").asText()).isEqualTo("OPEN_TO_RECOMMEND");
        assertThat(item.get("text").asText())
                .contains("Java Spring Boot", "Java开发", "上海", "五年后端开发经验",
                        "高级工程师 某公司", "负责交易系统", "网关项目", "统一鉴权网关", "某大学 计算机 本科");
    }

    @Test
    void embedResume_truncatesTextTo1500_andNormalizesLegacyVisibility() throws Exception {
        respond("/api/ai/matching/embed", 200, "{\"count\":1}");
        ResumeDocument doc = resumeDoc("res-long", null);
        doc.setSelfEvaluation("长".repeat(3000));

        aiClient.embedResume(doc);

        JsonNode item = new ObjectMapper().readTree(lastBody.get()).get("items").get(0);
        assertThat(item.get("text").asText()).hasSize(AiClient.MAX_EMBED_TEXT_LENGTH);
        // 历史文档缺省 visibility 归一为 APPLICATIONS_ONLY（不发送 null）
        assertThat(item.get("visibility").asText()).isEqualTo("APPLICATIONS_ONLY");
    }

    @Test
    void embedResume_sanitizesCityAndCategory_removesQuotesBackslashControlAndTruncates() throws Exception {
        respond("/api/ai/matching/embed", 200, "{\"count\":1}");
        ResumeDocument doc = resumeDoc("res-clean", "OPEN_TO_RECOMMEND");
        doc.getIntent().setExpectedCity("  \"上\\海\"\n\t市  ");
        doc.getIntent().setExpectedCategory("Java\"开发\\工程师\r\n" + "岗".repeat(120));

        aiClient.embedResume(doc);

        JsonNode item = new ObjectMapper().readTree(lastBody.get()).get("items").get(0);
        assertThat(item.get("city").asText()).isEqualTo("上 海 市");
        String category = item.get("category").asText();
        assertThat(category).hasSize(AiClient.MAX_SCALAR_FIELD_LENGTH);
        assertThat(category).startsWith("Java 开发 工程师 岗");
        assertThat(category).doesNotContain("\"", "\\", "\n", "\r", "\t");
        assertThat(lastInternalToken.get()).isEqualTo(INTERNAL_TOKEN);
    }

    @Test
    void embedResume_blankAfterSanitize_omitsCityAndCategoryFields() throws Exception {
        respond("/api/ai/matching/embed", 200, "{\"count\":1}");
        ResumeDocument doc = resumeDoc("res-blank-fields", "OPEN_TO_RECOMMEND");
        doc.getIntent().setExpectedCity(" \"\"\\\n\t ");
        doc.getIntent().setExpectedCategory("   ");

        aiClient.embedResume(doc);

        JsonNode item = new ObjectMapper().readTree(lastBody.get()).get("items").get(0);
        assertThat(item.has("city")).isFalse();
        assertThat(item.has("category")).isFalse();
        assertThat(item.get("text").asText()).isNotBlank();
    }

    @Test
    void embedResume_blankText_skipsRequestWithoutCallingAi() {
        respond("/api/ai/matching/embed", 200, "{\"count\":1}");
        ResumeDocument doc = new ResumeDocument();
        doc.setId("res-empty");
        doc.setVisibility("OPEN_TO_RECOMMEND");
        doc.setSkills(List.of("   "));
        doc.setSelfEvaluation(" \n\t ");

        aiClient.embedResume(doc);

        assertThat(lastPath.get()).isNull();
        assertThat(lastInternalToken.get()).isNull();
    }

    @Test
    void sanitizeScalarField_handlesNullBlankQuotesControlsAndLength() {
        assertThat(AiClient.sanitizeScalarField(null)).isNull();
        assertThat(AiClient.sanitizeScalarField("   ")).isNull();
        assertThat(AiClient.sanitizeScalarField(" \"\\\n\r\t ")).isNull();
        assertThat(AiClient.sanitizeScalarField("  上海  ")).isEqualTo("上海");
        assertThat(AiClient.sanitizeScalarField("a\"b\\c\nd\te")).isEqualTo("a b c d e");
        assertThat(AiClient.sanitizeScalarField("长".repeat(150))).hasSize(AiClient.MAX_SCALAR_FIELD_LENGTH);
    }

    @Test
    void embedResume_swallowsUpstreamErrorAndUnreachable() {
        respond("/api/ai/matching/embed", 503,
                "{\"code\":\"MILVUS_UNAVAILABLE\",\"message\":\"向量检索服务暂不可用\",\"requirement\":\"AI-MTC-01\"}");
        assertThatCode(() -> aiClient.embedResume(resumeDoc("res-1", "OPEN_TO_RECOMMEND")))
                .doesNotThrowAnyException();
        AiClient down = new AiClient("http://127.0.0.1:1", INTERNAL_TOKEN);
        assertThatCode(() -> down.embedResume(resumeDoc("res-1", "OPEN_TO_RECOMMEND")))
                .doesNotThrowAnyException();
    }

    @Test
    void removeResume_postsTypeAndIds() {
        respond("/api/ai/matching/embed/remove", 200, "{\"deleted\":1}");

        aiClient.removeResume("res-1");

        assertThat(lastPath.get()).isEqualTo("/api/ai/matching/embed/remove");
        assertThat(lastContentType.get()).startsWith("application/json");
        assertThat(lastInternalToken.get()).isEqualTo(INTERNAL_TOKEN);
        assertThat(lastBody.get()).contains("\"type\":\"RESUME\"").contains("\"ids\":[\"res-1\"]");
    }

    @Test
    void removeResume_swallowsUpstreamErrorAndUnreachable() {
        respond("/api/ai/matching/embed/remove", 503, "{\"code\":\"MILVUS_UNAVAILABLE\"}");
        assertThatCode(() -> aiClient.removeResume("res-1")).doesNotThrowAnyException();
        AiClient down = new AiClient("http://127.0.0.1:1", INTERNAL_TOKEN);
        assertThatCode(() -> down.removeResume("res-1")).doesNotThrowAnyException();
    }

    @Test
    void recommendResumes_postsJobQueryAndParsesItems() {
        respond("/api/ai/matching/recommend", 200,
                "{\"targetType\":\"RESUME\",\"queryMode\":\"ID\",\"items\":["
                        + "{\"id\":\"res-1\",\"score\":0.91,\"city\":\"上海\",\"category\":\"Java开发\"},"
                        + "{\"id\":\"res-2\",\"score\":0.8}]}");

        List<String> ids = aiClient.recommendResumes("100", "Java后端 Java Spring Boot", 6);

        assertThat(ids).containsExactly("res-1", "res-2");
        assertThat(lastPath.get()).isEqualTo("/api/ai/matching/recommend");
        assertThat(lastContentType.get()).startsWith("application/json");
        assertThat(lastInternalToken.get()).isEqualTo(INTERNAL_TOKEN);
        assertThat(lastBody.get())
                .contains("\"sourceType\":\"JOB\"")
                .contains("\"queryId\":\"100\"")
                .contains("\"queryText\":\"Java后端 Java Spring Boot\"")
                .contains("\"targetType\":\"RESUME\"")
                .contains("\"topK\":6");
    }

    @Test
    void recommendResumes_parsesNumericIdsAndSkipsMalformedEntries() {
        respond("/api/ai/matching/recommend", 200,
                "{\"targetType\":\"RESUME\",\"items\":[{\"score\":0.9},{\"id\":123},{\"id\":\"res-2\"}]}");

        assertThat(aiClient.recommendResumes(null, "Java", 5)).containsExactly("123", "res-2");
    }

    @Test
    void recommendResumes_upstream503OrInvalidStructure_returnsEmpty() {
        respond("/api/ai/matching/recommend", 503,
                "{\"code\":\"MILVUS_UNAVAILABLE\",\"message\":\"down\",\"requirement\":\"AI-MTC-03\",\"traceId\":\"t\"}");
        assertThat(aiClient.recommendResumes("100", "Java", 6)).isEmpty();
    }

    @Test
    void recommendResumes_missingItems_returnsEmpty() {
        respond("/api/ai/matching/recommend", 200, "{\"targetType\":\"RESUME\",\"queryMode\":\"NONE\"}");
        assertThat(aiClient.recommendResumes("100", "Java", 6)).isEmpty();
    }

    @Test
    void recommendResumes_unreachable_returnsEmpty() {
        AiClient down = new AiClient("http://127.0.0.1:1", INTERNAL_TOKEN);
        assertThat(down.recommendResumes("100", "Java", 6)).isEmpty();
    }

    @Test
    void embedResume_nullOrBlankId_isNoOp() {
        assertThatCode(() -> aiClient.embedResume(null)).doesNotThrowAnyException();
        ResumeDocument blank = resumeDoc(" ", "OPEN_TO_RECOMMEND");
        assertThatCode(() -> aiClient.embedResume(blank)).doesNotThrowAnyException();
        assertThat(lastPath.get()).isNull();
    }
}
