package com.zhipinyuntu.analytics.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.analytics.dto.InsightResponse;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 招聘分析洞察客户端（M3_CONTRACTS §2 / §5 AI-ANL-01）：
 * {@code POST {AI_SERVICE_URL}/api/ai/analysis/insight}，body {@code {scope:"HR"|"PLATFORM", stats:<统计数据>}}，
 * 响应 data {@code {summary, highlights[], suggestions[]}}（AI 服务直接返回数据本体，无 {@code Result} 信封）。
 *
 * <p>超时 30s。错误映射：超时 → {@code 50001 模型调用超时}；非 2xx / 连接失败 / 返回结构不合法 →
 * {@code 60003 服务暂不可用}。日志只记录状态与异常摘要，不记录 stats 明细。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class AiInsightClient {

    private static final Logger log = LoggerFactory.getLogger(AiInsightClient.class);

    /** AI 服务分析洞察接口路径（AI-ANL-01）。 */
    static final String INSIGHT_PATH = "/api/ai/analysis/insight";
    /** 连接超时。 */
    static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(2);
    /** 单请求超时（M3_CONTRACTS §2：30s）。 */
    static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(30);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final Duration requestTimeout;

    @Autowired
    public AiInsightClient(ObjectMapper objectMapper,
                           @Value("${zpy.ai-service-url:http://127.0.0.1:8200}") String baseUrl) {
        this(objectMapper, baseUrl, DEFAULT_CONNECT_TIMEOUT, DEFAULT_REQUEST_TIMEOUT);
    }

    /**
     * 可配置超时的构造（供单测验证超时映射，生产使用 2s 连接 / 30s 读取）。
     */
    AiInsightClient(ObjectMapper objectMapper, String baseUrl, Duration connectTimeout, Duration requestTimeout) {
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl != null && baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.requestTimeout = requestTimeout;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    /**
     * 调用 AI 招聘分析洞察（AI-ANL-01）。
     *
     * @param scope 分析范围：{@code HR} / {@code PLATFORM}
     * @param stats 与 dashboard 同口径的统计数据对象
     * @return AI 洞察 {@code {summary, highlights, suggestions}}
     * @throws BizException 50001 模型调用超时；60003 AI 服务不可用 / 返回结构不合法
     */
    public InsightResponse insight(String scope, Object stats) {
        String payload;
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("scope", scope);
            body.put("stats", stats);
            payload = objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            log.warn("AI 洞察请求序列化失败: {}", ex.getOriginalMessage());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + INSIGHT_PATH))
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException ex) {
            log.warn("调用 AI 分析洞察超时（{}s）", requestTimeout.toSeconds());
            throw new BizException(CommonErrorCode.AI_TIMEOUT);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("调用 AI 分析洞察被中断");
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        } catch (Exception ex) {
            log.warn("调用 AI 分析洞察失败: {}", ex.toString());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            log.warn("AI 分析洞察返回非 2xx: status={}", response.statusCode());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        return parseResponse(response.body());
    }

    private InsightResponse parseResponse(String rawBody) {
        JsonNode root;
        try {
            root = rawBody == null || rawBody.isBlank() ? null : objectMapper.readTree(rawBody);
        } catch (JsonProcessingException ex) {
            log.warn("AI 分析洞察返回非 JSON 响应");
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        if (root == null || !root.isObject()) {
            log.warn("AI 分析洞察返回结构不合法（非 JSON 对象）");
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        JsonNode summaryNode = root.get("summary");
        if (summaryNode == null || !summaryNode.isTextual() || summaryNode.asText().isBlank()) {
            log.warn("AI 分析洞察返回结构不合法（缺少 summary）");
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        return new InsightResponse(summaryNode.asText().trim(),
                readStringList(root.get("highlights"), "highlights"),
                readStringList(root.get("suggestions"), "suggestions"));
    }

    private List<String> readStringList(JsonNode node, String field) {
        if (node == null || !node.isArray()) {
            log.warn("AI 分析洞察返回结构不合法（缺少 {} 数组）", field);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        List<String> items = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isTextual()) {
                log.warn("AI 分析洞察返回结构不合法（{} 含非字符串项）", field);
                throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
            }
            String text = item.asText().trim();
            if (!text.isEmpty()) {
                items.add(text);
            }
        }
        return items;
    }
}
