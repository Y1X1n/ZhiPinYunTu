package com.zhipinyuntu.notify.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zhipinyuntu.notify.config.NotificationProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * NotificationSmsSender 单测（本地 HttpServer 桩）：启用条件（enabled + webhook-url）、
 * POST JSON {@code {type:"NOTIFY",phone,title,content}}、Bearer Token（为空不带）、非 2xx 失败。
 */
class NotificationSmsSenderTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;
    private boolean serverStopped;
    private String webhookUrl;
    private final AtomicReference<String> lastMethod = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastAuth = new AtomicReference<>();
    private final AtomicReference<String> lastContentType = new AtomicReference<>();
    private final AtomicInteger responseStatus = new AtomicInteger(200);

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sms", exchange -> {
            lastMethod.set(exchange.getRequestMethod());
            lastContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        webhookUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/sms";
    }

    @AfterEach
    void tearDown() {
        if (!serverStopped) {
            server.stop(0);
        }
    }

    private NotificationSmsSender sender(boolean enabled, String url, String token) {
        NotificationProperties properties = new NotificationProperties();
        properties.getSms().setEnabled(enabled);
        properties.getSms().setWebhookUrl(url);
        properties.getSms().setWebhookToken(token);
        return new NotificationSmsSender(properties, objectMapper);
    }

    @Test
    void notConfigured_whenDisabledEvenWithUrl() {
        NotificationSmsSender sender = sender(false, webhookUrl, "tok");
        assertThat(sender.isConfigured()).isFalse();
        assertThatThrownBy(() -> sender.send("13800138000", "t", "c"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(lastBody.get()).isNull();
    }

    @Test
    void notConfigured_whenEnabledButUrlBlank() {
        NotificationSmsSender sender = sender(true, "  ", "tok");
        assertThat(sender.isConfigured()).isFalse();
        assertThatThrownBy(() -> sender.send("13800138000", "t", "c"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void send_postsNotifyJsonWithBearerToken() throws Exception {
        NotificationSmsSender sender = sender(true, webhookUrl, "secret-token");
        assertThat(sender.isConfigured()).isTrue();

        sender.send("13800138000", "投递进展", "您的投递已进入面试阶段");

        assertThat(lastMethod.get()).isEqualTo("POST");
        assertThat(lastContentType.get()).startsWith("application/json");
        assertThat(lastAuth.get()).isEqualTo("Bearer secret-token");
        JsonNode body = objectMapper.readTree(lastBody.get());
        assertThat(body.path("type").asText()).isEqualTo("NOTIFY");
        assertThat(body.path("phone").asText()).isEqualTo("13800138000");
        assertThat(body.path("title").asText()).isEqualTo("投递进展");
        assertThat(body.path("content").asText()).isEqualTo("您的投递已进入面试阶段");
    }

    @Test
    void send_blankToken_omitsAuthorizationHeader() throws Exception {
        NotificationSmsSender sender = sender(true, webhookUrl, "");

        sender.send("13800138000", "标题", "内容");

        assertThat(lastAuth.get()).isNull();
        JsonNode body = objectMapper.readTree(lastBody.get());
        assertThat(body.path("type").asText()).isEqualTo("NOTIFY");
    }

    @Test
    void send_nullTitleAndContent_serializedAsEmptyStrings() throws Exception {
        NotificationSmsSender sender = sender(true, webhookUrl, "");

        sender.send("13800138000", null, null);

        JsonNode body = objectMapper.readTree(lastBody.get());
        assertThat(body.path("title").asText()).isEmpty();
        assertThat(body.path("content").asText()).isEmpty();
    }

    @Test
    void send_non2xxResponse_throws() {
        responseStatus.set(500);
        NotificationSmsSender sender = sender(true, webhookUrl, "tok");

        assertThatThrownBy(() -> sender.send("13800138000", "标题", "内容"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("500");
    }

    @Test
    void send_unreachableUrl_throws() {
        server.stop(0);
        serverStopped = true;
        NotificationSmsSender sender = sender(true, webhookUrl, "tok");

        assertThatThrownBy(() -> sender.send("13800138000", "标题", "内容"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("13800138000");
    }

    @Test
    void send_failureMessages_doNotContainPlaintextPhone() {
        responseStatus.set(500);
        NotificationSmsSender sender = sender(true, webhookUrl, "tok");

        assertThatThrownBy(() -> sender.send("13800138000", "标题", "内容"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("500")
                .hasMessageNotContaining("13800138000");
    }
}
