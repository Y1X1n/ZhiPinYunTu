package com.zhipinyuntu.talent.kb.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class KbAiClientTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    void embedCallsDirectAiPathWithInternalTokenAndCompanyId() throws Exception {
        AtomicReference<String> tokenHeader = new AtomicReference<>();
        AtomicReference<String> bodyRef = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/ai/talent-kb/embed", exchange -> {
            tokenHeader.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            bodyRef.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "{\"upsertedCount\":1,\"collection\":\"talent_kb_vec\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        KbAiClient client = new KbAiClient("http://127.0.0.1:" + server.getAddress().getPort(),
                "secret-token", new ObjectMapper(), HttpClient.newHttpClient());
        JsonNode result = client.embed(5L, List.of(Map.of(
                "itemId", 1L, "companyId", 77L, "itemCode", "X", "title", "t", "text", "t\nb")));

        assertEquals(1, result.path("upsertedCount").asInt());
        assertEquals("secret-token", tokenHeader.get());
        JsonNode sent = new ObjectMapper().readTree(bodyRef.get());
        assertEquals(5L, sent.path("packageId").asLong());
        assertEquals(77L, sent.path("items").get(0).path("companyId").asLong());
    }

    @Test
    void non2xxMapsToAiTimeout50001NotUnauthenticated() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/ai/talent-kb/search", exchange -> {
            byte[] response = "{\"code\":\"MILVUS_UNAVAILABLE\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        KbAiClient client = new KbAiClient("http://127.0.0.1:" + server.getAddress().getPort(),
                "token", new ObjectMapper(), HttpClient.newHttpClient());
        BizException ex = assertThrows(BizException.class,
                () -> client.search(1L, 2L, "q", List.of(), null, 5));
        assertEquals(50001, ex.getCode());
    }

    @Test
    void searchReturnsBareJsonIncludingDbFallbackNeeded() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/ai/talent-kb/search", exchange -> {
            byte[] response = "{\"items\":[],\"retrievalMode\":\"DB_FALLBACK_NEEDED\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        KbAiClient client = new KbAiClient("http://127.0.0.1:" + server.getAddress().getPort(),
                "token", new ObjectMapper(), HttpClient.newHttpClient());
        JsonNode node = client.search(1L, 2L, "估值", List.of("STAR_METHOD"), null, 5);
        assertEquals("DB_FALLBACK_NEEDED", node.path("retrievalMode").asText());
        assertTrue(node.has("code") == false);
    }
}
