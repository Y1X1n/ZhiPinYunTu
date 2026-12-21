package com.zhipinyuntu.job.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RestClientConfig 单测：channelWebhookRestClient 禁用重定向跟随（3xx 原样返回且不访问 Location 目标）。
 */
class RestClientConfigTest {

    private HttpServer server;
    private final AtomicInteger targetHits = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/redirect", exchange -> {
            int port = server.getAddress().getPort();
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/target");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/target", exchange -> {
            targetHits.incrementAndGet();
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void channelWebhookRestClient_doesNotFollowRedirects() {
        RestClient client = new RestClientConfig().channelWebhookRestClient(RestClient.builder());
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/redirect";

        int status = client.get().uri(url)
                .exchange((request, response) -> response.getStatusCode().value());

        assertThat(status).isEqualTo(302);
        assertThat(targetHits.get()).isZero();
    }
}
