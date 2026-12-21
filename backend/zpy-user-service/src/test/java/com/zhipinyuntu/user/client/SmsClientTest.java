package com.zhipinyuntu.user.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SmsClient 单测（M8）：HTTP webhook POST JSON {type:"CODE",phone,code,scene} + Bearer token、
 * 非 2xx / 不可达 → SmsSendException、未配置 → configured()=false 且发送抛异常。
 */
class SmsClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;
    private String webhookUrl;
    private final AtomicReference<String> capturedBody = new AtomicReference<>();
    private final AtomicReference<String> capturedAuth = new AtomicReference<>();
    private final AtomicInteger responseStatus = new AtomicInteger(200);

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sms", exchange -> {
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            capturedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] resp = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(responseStatus.get(), resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();
        webhookUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/sms";
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void configured_reflectsWebhookUrlPresence() {
        assertThat(new SmsClient("", "token", objectMapper).configured()).isFalse();
        assertThat(new SmsClient("  ", null, objectMapper).configured()).isFalse();
        assertThat(new SmsClient(webhookUrl, "token", objectMapper).configured()).isTrue();
    }

    @Test
    void sendCode_whenNotConfigured_throwsIllegalState() {
        SmsClient client = new SmsClient("", "token", objectMapper);

        assertThatThrownBy(() -> client.sendCode("13912345678", "123456", "RESET_PASSWORD"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void sendCode_postsJsonWithBearerToken() throws Exception {
        SmsClient client = new SmsClient(webhookUrl, "sms-secret", objectMapper);

        client.sendCode("13912345678", "123456", "RESET_PASSWORD");

        JsonNode json = objectMapper.readTree(capturedBody.get());
        assertThat(json.get("type").asText()).isEqualTo("CODE");
        assertThat(json.get("phone").asText()).isEqualTo("13912345678");
        assertThat(json.get("code").asText()).isEqualTo("123456");
        assertThat(json.get("scene").asText()).isEqualTo("RESET_PASSWORD");
        assertThat(capturedAuth.get()).isEqualTo("Bearer sms-secret");
    }

    @Test
    void sendCode_blankToken_omitsAuthorizationHeader() throws Exception {
        SmsClient client = new SmsClient(webhookUrl, "  ", objectMapper);

        client.sendCode("13912345678", "654321", "REGISTER");

        JsonNode json = objectMapper.readTree(capturedBody.get());
        assertThat(json.get("scene").asText()).isEqualTo("REGISTER");
        assertThat(capturedAuth.get()).isNull();
    }

    @Test
    void sendCode_non2xx_throwsSmsSendException() {
        responseStatus.set(500);
        SmsClient client = new SmsClient(webhookUrl, "token", objectMapper);

        assertThatThrownBy(() -> client.sendCode("13912345678", "123456", "RESET_PASSWORD"))
                .isInstanceOf(SmsClient.SmsSendException.class);
    }

    @Test
    void sendCode_malformedWebhookUrl_throwsSmsSendExceptionInsteadOfIllegalArgument() {
        SmsClient client = new SmsClient("ht tp://bad url", "token", objectMapper);

        assertThatThrownBy(() -> client.sendCode("13912345678", "123456", "RESET_PASSWORD"))
                .isInstanceOfSatisfying(SmsClient.SmsSendException.class, ex -> {
                    assertThat(ex.getMessage()).isEqualTo("短信发送失败");
                    assertThat(ex.getCause()).isInstanceOf(IllegalArgumentException.class);
                });
    }

    @Test
    void sendCode_illegalTokenCharacters_throwsSmsSendExceptionInsteadOfIllegalArgument() throws Exception {
        SmsClient client = new SmsClient(webhookUrl, "bad\ntoken", objectMapper);

        assertThatThrownBy(() -> client.sendCode("13912345678", "123456", "RESET_PASSWORD"))
                .isInstanceOfSatisfying(SmsClient.SmsSendException.class, ex -> {
                    assertThat(ex.getMessage()).isEqualTo("短信发送失败");
                    assertThat(ex.getCause()).isInstanceOf(IllegalArgumentException.class);
                });
        assertThat(capturedBody.get()).isNull();
    }

    @Test
    void sendCode_unreachable_throwsSmsSendException() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        SmsClient client = new SmsClient("http://127.0.0.1:" + closedPort + "/sms", "token", objectMapper);

        assertThatThrownBy(() -> client.sendCode("13912345678", "123456", "RESET_PASSWORD"))
                .isInstanceOf(SmsClient.SmsSendException.class);
    }
}
