package com.zhipinyuntu.talent.kb.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Java 直连 AI 知识向量接口客户端（不经网关，携带 X-Internal-Token，解析裸 JSON）。
 */
@Component
public class KbAiClient {

    private final String baseUrl;
    private final String internalToken;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired
    public KbAiClient(
            @Value("${zpy.ai-service-url:http://127.0.0.1:8200}") String aiServiceUrl,
            @Value("${zpy.internal-token:${INTERNAL_TOKEN:zpy-internal-dev-token}}") String internalToken,
            ObjectMapper objectMapper) {
        this(aiServiceUrl, internalToken, objectMapper,
                // 内网为明文 HTTP，JDK 默认 HTTP_2 会发 h2c 升级头导致 uvicorn/h11 丢弃请求体（服务端收到空 body 422），必须固定 HTTP/1.1
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build());
    }

    public KbAiClient(String aiServiceUrl, String internalToken, ObjectMapper objectMapper, HttpClient httpClient) {
        String trimmed = aiServiceUrl == null || aiServiceUrl.isBlank() ? "http://127.0.0.1:8200" : aiServiceUrl.trim();
        this.baseUrl = trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        this.internalToken = internalToken;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    /**
     * 批量写入 Milvus。每个 item 必须由调用方带 companyId，此处再做兜底校验防漏传。
     */
    public JsonNode embed(long packageId, List<Map<String, Object>> items) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("packageId", packageId);
        body.put("items", items);
        for (Map<String, Object> item : items) {
            if (!item.containsKey("companyId") || item.get("companyId") == null) {
                throw new IllegalArgumentException("embed item 必须携带 companyId");
            }
        }
        return post("/api/ai/talent-kb/embed", body, Duration.ofSeconds(60));
    }

    public JsonNode removeByItemIds(List<Long> itemIds) {
        return post("/api/ai/talent-kb/remove", Map.of("itemIds", itemIds == null ? List.of() : itemIds),
                Duration.ofSeconds(20));
    }

    public JsonNode removeByPackageId(long packageId) {
        return post("/api/ai/talent-kb/remove", Map.of("packageId", packageId), Duration.ofSeconds(20));
    }

    public JsonNode search(long companyId, long packageId, String queryText, List<String> kbTypes,
                           String jobFamily, int topK) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("companyId", companyId);
        body.put("packageId", packageId);
        body.put("queryText", queryText);
        if (kbTypes != null && !kbTypes.isEmpty()) {
            body.put("kbTypes", kbTypes);
        }
        if (jobFamily != null && !jobFamily.isBlank()) {
            body.put("jobFamily", jobFamily);
        }
        body.put("topK", Math.max(1, Math.min(20, topK)));
        return post("/api/ai/talent-kb/search", body, Duration.ofSeconds(20));
    }

    public JsonNode post(String path, Object body, Duration timeout) {
        try {
            byte[] payload = objectMapper.writeValueAsBytes(body);
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(timeout)
                    .header("X-Internal-Token", internalToken == null ? "" : internalToken)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String snippet = response.body() == null ? "" : response.body().substring(0, Math.min(500, response.body().length()));
                throw new BizException(CommonErrorCode.AI_TIMEOUT,
                        "AI 知识库接口返回非成功状态 HTTP " + response.statusCode() + " body=" + snippet);
            }
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null || !root.isObject()) {
                throw new BizException(CommonErrorCode.AI_TIMEOUT, "AI 知识库接口返回非 JSON 对象");
            }
            return root;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BizException(CommonErrorCode.AI_TIMEOUT, "AI 知识库接口调用被中断或超时");
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BizException(CommonErrorCode.AI_TIMEOUT, "AI 知识库服务暂不可用或连接超时");
        }
    }
}
