package com.zhipinyuntu.analytics.client;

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
 * CompanyClient 单测（本地 HttpServer 桩）：转发 HR Authorization 取 companyId、无公司返回 null、
 * 20003 / 60003 错误映射。
 */
class CompanyClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;
    private CompanyClient client;
    private final AtomicReference<String> lastAuth = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/api/company/companies/mine", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            lastAuth.set(auth);
            switch (String.valueOf(exchange.getRequestMethod())) {
                case "GET" -> {
                    if ("Bearer hr-token".equals(auth)) {
                        respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":{\"id\":5,\"name\":\"某某科技\"}}");
                    } else if ("Bearer hr-no-company".equals(auth)) {
                        respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":null}");
                    } else if ("Bearer hr-forbidden".equals(auth)) {
                        respond(exchange, 403, "{\"code\":20003,\"message\":\"无权限访问\",\"data\":null}");
                    } else {
                        respond(exchange, 500, "{\"code\":60999,\"message\":\"err\",\"data\":null}");
                    }
                }
                default -> respond(exchange, 405, "{\"code\":10002,\"message\":\"method\",\"data\":null}");
            }
        });
        server.start();
        client = new CompanyClient(new ServiceHttpClient(objectMapper), baseUrl);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String json)
            throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void assertBizCode(Runnable call, int expectedCode) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(BizException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(expectedCode));
    }

    @Test
    void getCompanyId_forwardsAuthorizationAndReturnsId() {
        Long companyId = client.getCompanyId("Bearer hr-token");

        assertThat(companyId).isEqualTo(5L);
        assertThat(lastAuth.get()).isEqualTo("Bearer hr-token");
    }

    @Test
    void getCompanyId_noCompany_returnsNull() {
        assertThat(client.getCompanyId("Bearer hr-no-company")).isNull();
    }

    @Test
    void getCompanyId_forbidden_mapsTo20003() {
        assertBizCode(() -> client.getCompanyId("Bearer hr-forbidden"), 20003);
    }

    @Test
    void getCompanyId_serverError_mapsTo60003() {
        assertBizCode(() -> client.getCompanyId("Bearer hr-err"), 60003);
    }

    @Test
    void getCompanyId_blankAuthorization_mapsTo20003() {
        assertBizCode(() -> client.getCompanyId(" "), 20003);
    }
}
