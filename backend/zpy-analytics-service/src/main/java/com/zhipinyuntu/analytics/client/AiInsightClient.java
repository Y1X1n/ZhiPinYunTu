package com.zhipinyuntu.analytics.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.analytics.dto.ForecastResponse;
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
 * AI 招聘分析客户端（M3_CONTRACTS §2 / §5 AI-ANL-01 / M8_CONTRACTS §4.2 AI-ANL-02）：
 * <ul>
 *   <li>洞察：{@code POST {AI_SERVICE_URL}/api/ai/analysis/insight}，body {@code {scope, stats}}，
 *       响应 {@code {summary, highlights[], suggestions[]}}；</li>
 *   <li>预测：{@code POST {AI_SERVICE_URL}/api/ai/analysis/forecast}，body {@code {scope, stats, horizonDays:30}}，
 *       响应 {@code {summary, demandTrend, recruitmentDifficulty, timeToHire, supplyGap, risks[], actions[]}}。</li>
 * </ul>
 * AI 服务直接返回数据本体，无 {@code Result} 信封。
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
    /** AI 服务趋势预测接口路径（AI-ANL-02）。 */
    static final String FORECAST_PATH = "/api/ai/analysis/forecast";
    /** 预测跨度（天，M8_CONTRACTS §4.2 / §10.2 默认 30）。 */
    static final int HORIZON_DAYS = 30;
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
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scope", scope);
        body.put("stats", stats);
        String raw = post(INSIGHT_PATH, "AI 分析洞察", body);
        return parseResponse(raw);
    }

    /**
     * 调用 AI 趋势预测（AI-ANL-02，M8_CONTRACTS §4.2 / §10.2）。
     *
     * @param scope 分析范围：{@code HR} / {@code PLATFORM}
     * @param stats 与 dashboard 同口径的统计数据对象（附近期趋势 / 平均响应天数等）
     * @return AI 预测响应体 {@code {summary, demandTrend, recruitmentDifficulty, timeToHire, supplyGap, risks, actions}}
     * @throws BizException 50001 模型调用超时；60003 AI 服务不可用 / 返回结构不合法（映射与 {@link #insight} 一致）
     */
    public ForecastResponse forecast(String scope, Object stats) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scope", scope);
        body.put("stats", stats);
        body.put("horizonDays", HORIZON_DAYS);
        String raw = post(FORECAST_PATH, "AI 趋势预测", body);
        return parseForecast(raw);
    }

    /**
     * 序列化请求体并 POST 到 AI 服务，返回 2xx 响应原文；异常统一映射 50001 / 60003。
     */
    private String post(String path, String label, Map<String, Object> body) {
        String payload;
        try {
            payload = objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            log.warn("{}请求序列化失败: {}", label, ex.getOriginalMessage());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException ex) {
            log.warn("调用{}超时（{}s）", label, requestTimeout.toSeconds());
            throw new BizException(CommonErrorCode.AI_TIMEOUT);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("调用{}被中断", label);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        } catch (Exception ex) {
            log.warn("调用{}失败: {}", label, ex.toString());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            log.warn("{}返回非 2xx: status={}", label, response.statusCode());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        return response.body();
    }

    // ------------------------------------------------------------------
    // 洞察响应解析
    // ------------------------------------------------------------------

    private InsightResponse parseResponse(String rawBody) {
        JsonNode root = readRoot(rawBody, "AI 分析洞察");
        JsonNode summaryNode = root.get("summary");
        if (summaryNode == null || !summaryNode.isTextual() || summaryNode.asText().isBlank()) {
            log.warn("AI 分析洞察返回结构不合法（缺少 summary）");
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        return new InsightResponse(summaryNode.asText().trim(),
                readStringList(root.get("highlights"), "highlights", "AI 分析洞察"),
                readStringList(root.get("suggestions"), "suggestions", "AI 分析洞察"));
    }

    // ------------------------------------------------------------------
    // 预测响应解析（字段严格校验，结构不合法 → 60003）
    // ------------------------------------------------------------------

    private ForecastResponse parseForecast(String rawBody) {
        String label = "AI 趋势预测";
        JsonNode root = readRoot(rawBody, label);
        JsonNode summaryNode = root.get("summary");
        if (summaryNode == null || !summaryNode.isTextual() || summaryNode.asText().isBlank()) {
            log.warn("{}返回结构不合法（缺少 summary）", label);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        return new ForecastResponse(
                summaryNode.asText().trim(),
                readSignal(root.get("demandTrend"), "demandTrend", label),
                readSignal(root.get("recruitmentDifficulty"), "recruitmentDifficulty", label),
                readTimeToHire(root.get("timeToHire"), label),
                readSupplyGap(root.get("supplyGap"), label),
                readStringList(root.get("risks"), "risks", label),
                readStringList(root.get("actions"), "actions", label));
    }

    private JsonNode readRoot(String rawBody, String label) {
        JsonNode root;
        try {
            root = rawBody == null || rawBody.isBlank() ? null : objectMapper.readTree(rawBody);
        } catch (JsonProcessingException ex) {
            log.warn("{}返回非 JSON 响应", label);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        if (root == null || !root.isObject()) {
            log.warn("{}返回结构不合法（非 JSON 对象）", label);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        return root;
    }

    private ForecastResponse.Signal readSignal(JsonNode node, String field, String label) {
        if (node == null || !node.isObject()) {
            log.warn("{}返回结构不合法（缺少 {} 对象）", label, field);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        JsonNode levelNode = node.get("level");
        if (levelNode == null || !levelNode.isTextual() || levelNode.asText().isBlank()) {
            log.warn("{}返回结构不合法（{} 缺少 level）", label, field);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        JsonNode scoreNode = node.get("score");
        if (scoreNode == null || !scoreNode.isNumber()) {
            log.warn("{}返回结构不合法（{} 缺少 score）", label, field);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        List<String> reasons = readStringList(node.get("reasons"), field + ".reasons", label);
        return new ForecastResponse.Signal(levelNode.asText().trim(), scoreNode.asInt(), reasons);
    }

    private ForecastResponse.TimeToHire readTimeToHire(JsonNode node, String label) {
        if (node == null || !node.isObject()) {
            log.warn("{}返回结构不合法（缺少 timeToHire 对象）", label);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        Integer estimatedDays = readInt(node, "estimatedDays", label);
        Integer rangeMin = readInt(node, "rangeMin", label);
        Integer rangeMax = readInt(node, "rangeMax", label);
        if (estimatedDays == null || rangeMin == null || rangeMax == null) {
            log.warn("{}返回结构不合法（timeToHire 数值字段缺失）", label);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        JsonNode basisNode = node.get("basis");
        if (basisNode == null || !basisNode.isTextual()) {
            log.warn("{}返回结构不合法（timeToHire 缺少 basis）", label);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        return new ForecastResponse.TimeToHire(estimatedDays, rangeMin, rangeMax, basisNode.asText().trim());
    }

    private ForecastResponse.SupplyGap readSupplyGap(JsonNode node, String label) {
        if (node == null || !node.isObject()) {
            log.warn("{}返回结构不合法（缺少 supplyGap 对象）", label);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        JsonNode conclusionNode = node.get("conclusion");
        if (conclusionNode == null || !conclusionNode.isTextual()) {
            log.warn("{}返回结构不合法（supplyGap 缺少 conclusion）", label);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        JsonNode ratioNode = node.get("ratio");
        Double ratio;
        if (ratioNode == null || ratioNode.isNull()) {
            ratio = null;
        } else if (ratioNode.isNumber()) {
            ratio = ratioNode.asDouble();
        } else {
            log.warn("{}返回结构不合法（supplyGap.ratio 非数值）", label);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        return new ForecastResponse.SupplyGap(ratio, conclusionNode.asText().trim());
    }

    private static Integer readInt(JsonNode node, String field, String label) {
        JsonNode value = node.get(field);
        if (value == null || !value.isNumber()) {
            return null;
        }
        return value.asInt();
    }

    private List<String> readStringList(JsonNode node, String field, String label) {
        if (node == null || !node.isArray()) {
            log.warn("{}返回结构不合法（缺少 {} 数组）", label, field);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
        List<String> items = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isTextual()) {
                log.warn("{}返回结构不合法（{} 含非字符串项）", label, field);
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
