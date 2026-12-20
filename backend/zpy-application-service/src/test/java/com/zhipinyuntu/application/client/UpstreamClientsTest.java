package com.zhipinyuntu.application.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 下游客户端单测（本地 HttpServer 桩）：JobClient / ResumeClient / CompanyClient 的路径、请求头、
 * Result 信封解析与错误码映射（40010 / 20003 / 41001 / 60003）。
 */
class UpstreamClientsTest {

    private static final String INTERNAL_TOKEN = "test-internal-token";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;
    private String baseUrl;
    private ServiceHttpClient http;
    private final Map<String, String> lastAuthByPath = new ConcurrentHashMap<>();
    private final AtomicReference<String> lastInternalToken = new AtomicReference<>();
    private final AtomicInteger applyCount = new AtomicInteger();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        // job-service: 100 正常 / 404 -> 40010 / 500 -> 60003 / apply-count
        server.createContext("/api/job/internal/jobs/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            lastInternalToken.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            lastAuthByPath.put(path, String.valueOf(exchange.getRequestMethod()));
            if (path.endsWith("/apply-count")) {
                applyCount.incrementAndGet();
                respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":null}");
                return;
            }
            if (path.endsWith("/100")) {
                respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":{"
                        + "\"id\":100,\"hrUserId\":7,\"companyId\":5,\"companyName\":\"某某科技\","
                        + "\"title\":\"Java后端\",\"description\":\"负责后端\","
                        + "\"profile\":{\"skills\":[\"Java\"],\"dimensions\":[],\"summary\":\"s\"},"
                        + "\"city\":\"上海\",\"category\":\"Java\",\"workType\":\"FULL_TIME\","
                        + "\"salaryMin\":20000,\"salaryMax\":35000,\"salaryNegotiable\":false,"
                        + "\"experience\":\"3-5年\",\"education\":\"本科\",\"status\":\"PUBLISHED\",\"headcount\":3}}");
                return;
            }
            if (path.endsWith("/404")) {
                respond(exchange, 200, "{\"code\":40010,\"message\":\"职位不存在\",\"data\":null}");
                return;
            }
            if (path.endsWith("/102")) {
                respond(exchange, 200, "{\"code\":40002,\"message\":\"职位已下线或已过期\",\"data\":null}");
                return;
            }
            respond(exchange, 500, "{\"code\":60999,\"message\":\"err\",\"data\":null}");
        });

        // resume-service
        server.createContext("/api/resume/resumes/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            lastAuthByPath.put(path, String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            if (path.endsWith("/r-1")) {
                respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":{"
                        + "\"_id\":\"r-1\",\"basic\":{\"name\":\"张三\"},\"skills\":[\"Java\"]}}");
                return;
            }
            if (path.endsWith("/r-not-owned")) {
                respond(exchange, 200, "{\"code\":20003,\"message\":\"无权限访问\",\"data\":null}");
                return;
            }
            if (path.endsWith("/r-missing")) {
                respond(exchange, 200, "{\"code\":41001,\"message\":\"简历不存在\",\"data\":null}");
                return;
            }
            respond(exchange, 401, "{\"code\":20001,\"message\":\"未登录或 Token 失效\",\"data\":null}");
        });

        // company-service
        server.createContext("/api/company/companies/mine", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            lastAuthByPath.put("/api/company/companies/mine", String.valueOf(auth));
            if ("Bearer hr-token".equals(auth)) {
                respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":{\"id\":5,\"name\":\"某某科技\"}}");
                return;
            }
            if ("Bearer hr-no-company".equals(auth)) {
                respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":null}");
                return;
            }
            respond(exchange, 403, "{\"code\":20003,\"message\":\"无权限访问\",\"data\":null}");
        });
        server.start();
        http = new ServiceHttpClient(objectMapper);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String json)
            throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private JobClient jobClient(String url) {
        return new JobClient(http, objectMapper, url, INTERNAL_TOKEN);
    }

    private ResumeClient resumeClient(String url) {
        return new ResumeClient(http, url);
    }

    private CompanyClient companyClient(String url) {
        return new CompanyClient(http, url);
    }

    @Test
    void jobClient_getJob_parsesSnapshotAndSendsInternalToken() {
        JobSnapshot job = jobClient(baseUrl).getJob(100L);

        assertThat(job.id()).isEqualTo(100L);
        assertThat(job.hrUserId()).isEqualTo(7L);
        assertThat(job.companyId()).isEqualTo(5L);
        assertThat(job.title()).isEqualTo("Java后端");
        assertThat(job.companyName()).isEqualTo("某某科技");
        assertThat(job.status()).isEqualTo("PUBLISHED");
        assertThat(job.profile().path("skills").get(0).asText()).isEqualTo("Java");
        assertThat(lastInternalToken.get()).isEqualTo(INTERNAL_TOKEN);
    }

    @Test
    void jobClient_getJob_notFound_throws40010() {
        assertThatThrownBy(() -> jobClient(baseUrl).getJob(404L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
    }

    @Test
    void jobClient_getJob_offlineCode_throws40002() {
        assertThatThrownBy(() -> jobClient(baseUrl).getJob(102L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40002));
    }

    @Test
    void jobClient_getJob_serverError_throws60003() {
        assertThatThrownBy(() -> jobClient(baseUrl).getJob(500L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }

    @Test
    void jobClient_getJob_unreachable_throws60003() {
        assertThatThrownBy(() -> jobClient("http://127.0.0.1:1").getJob(100L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }

    @Test
    void jobClient_incrementApplyCount_postsAndNeverThrows() {
        jobClient(baseUrl).incrementApplyCount(100L);
        assertThat(applyCount.get()).isEqualTo(1);
        assertThat(lastInternalToken.get()).isEqualTo(INTERNAL_TOKEN);

        assertThatCode(() -> jobClient(baseUrl).incrementApplyCount(500L)).doesNotThrowAnyException();
        assertThatCode(() -> jobClient("http://127.0.0.1:1").incrementApplyCount(100L)).doesNotThrowAnyException();
    }

    @Test
    void resumeClient_getResume_forwardsAuthorizationAndReturnsSnapshot() {
        JsonNode node = resumeClient(baseUrl).getResume("r-1", "Bearer seeker-token");

        assertThat(node.path("_id").asText()).isEqualTo("r-1");
        assertThat(node.path("basic").path("name").asText()).isEqualTo("张三");
        assertThat(lastAuthByPath.get("/api/resume/resumes/r-1")).isEqualTo("Bearer seeker-token");
    }

    @Test
    void resumeClient_getResume_mapsErrors() {
        assertThatThrownBy(() -> resumeClient(baseUrl).getResume("r-missing", "Bearer seeker-token"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41001));
        assertThatThrownBy(() -> resumeClient(baseUrl).getResume("r-not-owned", "Bearer seeker-token"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        assertThatThrownBy(() -> resumeClient(baseUrl).getResume("r-other", "Bearer seeker-token"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20001));
        assertThatThrownBy(() -> resumeClient("http://127.0.0.1:1").getResume("r-1", "Bearer x"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }

    @Test
    void companyClient_getCompanyId_returnsIdOrNull() {
        assertThat(companyClient(baseUrl).getCompanyId("Bearer hr-token")).isEqualTo(5L);
        assertThat(companyClient(baseUrl).getCompanyId("Bearer hr-no-company")).isNull();
    }

    @Test
    void companyClient_getCompanyId_mapsForbiddenAndUnreachable() {
        assertThatThrownBy(() -> companyClient(baseUrl).getCompanyId("Bearer seeker-token"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        assertThatThrownBy(() -> companyClient(baseUrl).getCompanyId(null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        assertThatThrownBy(() -> companyClient("http://127.0.0.1:1").getCompanyId("Bearer hr-token"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
    }
}
