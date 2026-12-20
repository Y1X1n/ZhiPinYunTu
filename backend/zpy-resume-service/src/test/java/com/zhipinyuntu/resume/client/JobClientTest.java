package com.zhipinyuntu.resume.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * JobClient 单测（本地 HttpServer 桩，M5_CONTRACTS §2）：路径 / X-Internal-Token 请求头 / Result 信封解析，
 * 以及失败映射（不存在 / 非 2xx / 非 JSON / 缺 data / 不可达 → 40010，显式 40002 → 40002）。
 */
class JobClientTest {

    private static final String INTERNAL_TOKEN = "test-internal-token";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;
    private String baseUrl;
    private JobClient client;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastInternalToken = new AtomicReference<>();
    private final AtomicReference<String> lastMethod = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        client = new JobClient(objectMapper, baseUrl, INTERNAL_TOKEN);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void respond(String path, int status, String json) {
        server.createContext(path, exchange -> {
            lastPath.set(exchange.getRequestURI().getPath());
            lastMethod.set(exchange.getRequestMethod());
            lastInternalToken.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @Test
    void getJob_parsesSnapshot_sendsInternalToken() {
        respond("/api/job/internal/jobs/100", 200, "{\"code\":0,\"message\":\"ok\",\"data\":{"
                + "\"id\":100,\"hrUserId\":7,\"companyId\":5,\"companyName\":\"某某科技\","
                + "\"title\":\"Java后端开发工程师\",\"description\":\"负责后端开发\","
                + "\"profile\":{\"skills\":[\"Java\",\"Spring Boot\"],\"dimensions\":[],\"summary\":\"s\"},"
                + "\"city\":\"上海\",\"category\":\"后端开发\",\"workType\":\"FULL_TIME\","
                + "\"salaryMin\":20000,\"salaryMax\":35000,\"salaryNegotiable\":false,"
                + "\"experience\":\"3-5年\",\"education\":\"本科\",\"status\":\"PUBLISHED\"}}");

        JobSnapshot job = client.getJob(100L);

        assertThat(job.id()).isEqualTo(100L);
        assertThat(job.hrUserId()).isEqualTo(7L);
        assertThat(job.companyId()).isEqualTo(5L);
        assertThat(job.title()).isEqualTo("Java后端开发工程师");
        assertThat(job.category()).isEqualTo("后端开发");
        assertThat(job.status()).isEqualTo("PUBLISHED");
        assertThat(job.profile().path("skills").get(0).asText()).isEqualTo("Java");
        assertThat(job.profile().path("skills").get(1).asText()).isEqualTo("Spring Boot");
        assertThat(lastPath.get()).isEqualTo("/api/job/internal/jobs/100");
        assertThat(lastMethod.get()).isEqualTo("GET");
        assertThat(lastInternalToken.get()).isEqualTo(INTERNAL_TOKEN);
    }

    @Test
    void getJob_businessCode40010_throws40010() {
        respond("/api/job/internal/jobs/404", 200, "{\"code\":40010,\"message\":\"职位不存在\",\"data\":null}");

        assertThatThrownBy(() -> client.getJob(404L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
    }

    @Test
    void getJob_businessCode40002_throws40002() {
        respond("/api/job/internal/jobs/102", 200, "{\"code\":40002,\"message\":\"职位已下线或已过期\",\"data\":null}");

        assertThatThrownBy(() -> client.getJob(102L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40002));
    }

    @Test
    void getJob_serverErrorNonJsonOrMissingData_throws40010() {
        respond("/api/job/internal/jobs/500", 500, "{\"code\":60999,\"message\":\"err\",\"data\":null}");
        assertThatThrownBy(() -> client.getJob(500L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));

        server.createContext("/api/job/internal/jobs/501", exchange -> {
            byte[] bytes = "<html>bad gateway</html>".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(502, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        assertThatThrownBy(() -> client.getJob(501L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));

        server.createContext("/api/job/internal/jobs/502", exchange -> {
            byte[] bytes = "{\"code\":0,\"message\":\"ok\",\"data\":null}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        assertThatThrownBy(() -> client.getJob(502L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
    }

    @Test
    void getJob_unreachable_throws40010() {
        JobClient down = new JobClient(objectMapper, "http://127.0.0.1:1", INTERNAL_TOKEN);

        assertThatThrownBy(() -> down.getJob(100L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40010));
    }

    @Test
    void baseUrlWithTrailingSlash_isNormalized() {
        respond("/api/job/internal/jobs/100", 200, "{\"code\":0,\"message\":\"ok\",\"data\":{"
                + "\"id\":100,\"title\":\"t\",\"status\":\"PUBLISHED\"}}");
        JobClient withSlash = new JobClient(objectMapper, baseUrl + "/", INTERNAL_TOKEN);

        JobSnapshot job = withSlash.getJob(100L);

        assertThat(job.id()).isEqualTo(100L);
        assertThat(lastPath.get()).isEqualTo("/api/job/internal/jobs/100");
    }
}
