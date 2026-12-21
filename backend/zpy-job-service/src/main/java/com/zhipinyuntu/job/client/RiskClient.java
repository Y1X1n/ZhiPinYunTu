package com.zhipinyuntu.job.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * user-service 风控规则客户端（M7_CONTRACTS §3.1 / ADM-SYS-04）。
 *
 * <p>调用内部接口 {@code GET /api/user/internal/risk/sensitive-words}（{@code @InternalApi}，请求头
 * {@code X-Internal-Token}；连接 1s / 读取 3s 见 {@code userRestClient}），解析统一 {@code Result} 信封
 * {@code {code, message, data}}，其中 {@code data = {sensitiveEnabled, blockOnHigh, words: [{word, category, level}]}}。</p>
 *
 * <p>任何异常 / 非 2xx / {@code code != 0} / 结构非法 → 记 warn 日志并返回 {@link Optional#empty()}，
 * 由提交发布逻辑降级（不阻塞提交，与 AI 合规检查降级一致）。日志不打印内部 Token。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class RiskClient {

    private static final Logger log = LoggerFactory.getLogger(RiskClient.class);

    /** 敏感词缺省分类（与 user-service 敏感词库默认值一致）。 */
    static final String DEFAULT_CATEGORY = "违禁词";

    private final RestClient userRestClient;
    private final ObjectMapper objectMapper;
    private final String internalToken;

    public RiskClient(@Qualifier("userRestClient") RestClient userRestClient,
                      ObjectMapper objectMapper,
                      @Value("${zpy.internal-token:zpy-internal-dev-token}") String internalToken) {
        this.userRestClient = userRestClient;
        this.objectMapper = objectMapper;
        this.internalToken = internalToken;
    }

    /**
     * 获取风控规则（敏感词检测开关、高风险拦截开关与启用中的敏感词库）。
     *
     * @return 风控规则；user-service 不可用 / 返回不合法时返回 {@link Optional#empty()}（调用方降级为不检测）
     */
    public Optional<RiskRules> fetchRules() {
        try {
            String raw = userRestClient.get()
                    .uri("/api/user/internal/risk/sensitive-words")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(String.class);
            return parse(raw);
        } catch (Exception ex) {
            log.warn("调用 user-service 风控规则失败，跳过本地敏感词检测: {}", ex.toString());
            return Optional.empty();
        }
    }

    private Optional<RiskRules> parse(String raw) {
        JsonNode node;
        try {
            node = objectMapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
        } catch (Exception ex) {
            log.warn("解析 user-service 风控规则响应失败，跳过本地敏感词检测: {}", ex.toString());
            return Optional.empty();
        }
        if (node == null || !node.isObject()) {
            log.warn("user-service 风控规则响应结构非法（非 JSON 对象），跳过本地敏感词检测");
            return Optional.empty();
        }
        JsonNode codeNode = node.get("code");
        if (codeNode == null || !codeNode.canConvertToInt() || codeNode.asInt() != 0) {
            log.warn("user-service 风控规则返回业务失败 code={}，跳过本地敏感词检测",
                    codeNode == null ? "null" : codeNode.asText());
            return Optional.empty();
        }
        JsonNode data = node.get("data");
        if (data == null || !data.isObject()) {
            log.warn("user-service 风控规则响应缺少 data，跳过本地敏感词检测");
            return Optional.empty();
        }
        JsonNode sensitiveEnabled = data.get("sensitiveEnabled");
        JsonNode blockOnHigh = data.get("blockOnHigh");
        JsonNode wordsNode = data.get("words");
        if (sensitiveEnabled == null || !sensitiveEnabled.isBoolean()
                || blockOnHigh == null || !blockOnHigh.isBoolean()
                || wordsNode == null || !wordsNode.isArray()) {
            log.warn("user-service 风控规则响应结构非法（字段缺失或类型不符），跳过本地敏感词检测");
            return Optional.empty();
        }
        List<SensitiveWord> words = new ArrayList<>();
        for (JsonNode item : wordsNode) {
            if (item == null || !item.isObject()) {
                log.warn("user-service 风控规则敏感词项结构非法，跳过本地敏感词检测");
                return Optional.empty();
            }
            String word = item.path("word").asText("").trim();
            String category = item.path("category").asText("").trim();
            String level = item.path("level").asText("").trim().toUpperCase(Locale.ROOT);
            if (word.isEmpty() || !isValidLevel(level)) {
                log.warn("user-service 风控规则敏感词项非法（word 为空或 level 非法），跳过本地敏感词检测");
                return Optional.empty();
            }
            words.add(new SensitiveWord(word, category.isEmpty() ? DEFAULT_CATEGORY : category, level));
        }
        return Optional.of(new RiskRules(sensitiveEnabled.asBoolean(), blockOnHigh.asBoolean(), words));
    }

    private static boolean isValidLevel(String level) {
        return "HIGH".equals(level) || "MEDIUM".equals(level) || "LOW".equals(level);
    }

    /**
     * 风控规则：敏感词检测开关、高风险拦截开关与启用中的敏感词列表。
     */
    public record RiskRules(boolean sensitiveEnabled, boolean blockOnHigh, List<SensitiveWord> words) {
        public RiskRules {
            words = words == null ? List.of() : List.copyOf(words);
        }
    }

    /**
     * 敏感词项：词、分类、风险等级（HIGH / MEDIUM / LOW）。
     */
    public record SensitiveWord(String word, String category, String level) {
    }
}
