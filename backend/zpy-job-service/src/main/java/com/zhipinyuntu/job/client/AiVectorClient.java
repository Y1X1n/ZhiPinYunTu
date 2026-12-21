package com.zhipinyuntu.job.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import com.zhipinyuntu.job.domain.Job;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AI 向量服务客户端（M8_CONTRACTS §5.3 / §11.2：AI-MTC-01 / AI-MTC-03）。
 *
 * <ul>
 *   <li>{@code embedJob(job)} → {@code POST /api/ai/matching/embed}（单条 JOB 向量入库，返回是否成功）；</li>
 *   <li>{@code removeJob(jobId)} → {@code POST /api/ai/matching/embed/remove}；</li>
 *   <li>{@code recommendJobs(queryId, queryText, city, topK)} → {@code POST /api/ai/matching/recommend}
 *       （sourceType=RESUME → targetType=JOB），按相似度顺序解析职位 id 列表。</li>
 * </ul>
 *
 * <p>向量服务不可用不影响主流程：任何异常 / 非 2xx / 业务失败一律吞掉记日志，返回空列表 / false / void。</p>
 *
 * <p>三个向量路由读写共享 Milvus，AI 服务要求请求头 {@code X-Internal-Token} 与
 * {@code INTERNAL_TOKEN} 一致（缺失 / 不符 403 {@code FORBIDDEN}）；Token 取自
 * {@code zpy.internal-token}（默认 {@code zpy-internal-dev-token}），日志不打印 Token。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class AiVectorClient {

    private static final Logger log = LoggerFactory.getLogger(AiVectorClient.class);

    static final int DESCRIPTION_MAX_LENGTH = 1500;
    /** AI 嵌入请求 text 校验上限（M8_CONTRACTS §11.2：≤4000）。 */
    static final int TEXT_MAX_LENGTH = 4000;
    static final String TYPE_JOB = "JOB";
    static final String TYPE_RESUME = "RESUME";

    private final RestClient vectorRestClient;
    private final ObjectMapper objectMapper;
    private final String internalToken;

    public AiVectorClient(@Qualifier("aiVectorRestClient") RestClient vectorRestClient,
                          ObjectMapper objectMapper,
                          @Value("${zpy.internal-token:zpy-internal-dev-token}") String internalToken) {
        this.vectorRestClient = vectorRestClient;
        this.objectMapper = objectMapper;
        this.internalToken = internalToken == null ? "" : internalToken;
    }

    /**
     * 写入 / 更新单个职位的向量（{@code POST /api/ai/matching/embed}）。
     *
     * @return 成功（2xx 且业务码为 0 / 无 code 字段）返回 true；任何异常返回 false（不抛出）
     */
    public boolean embedJob(Job job) {
        if (job == null) {
            return false;
        }
        try {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", String.valueOf(job.id()));
            item.put("type", TYPE_JOB);
            item.put("text", buildJobText(job));
            item.put("city", job.city());
            item.put("category", job.category());
            item.put("status", job.status() == null ? null : job.status().name());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("items", List.of(item));
            String raw = vectorRestClient.post()
                    .uri("/api/ai/matching/embed")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            return isSuccess(raw);
        } catch (Exception ex) {
            log.warn("AI 职位向量写入失败，忽略 jobId={}: {}", job.id(), ex.toString());
            return false;
        }
    }

    /**
     * 删除职位向量（{@code POST /api/ai/matching/embed/remove}）；失败只记日志。
     */
    public void removeJob(long jobId) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("type", TYPE_JOB);
            body.put("ids", List.of(String.valueOf(jobId)));
            vectorRestClient.post()
                    .uri("/api/ai/matching/embed/remove")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
        } catch (Exception ex) {
            log.warn("AI 职位向量删除失败，忽略 jobId={}: {}", jobId, ex.toString());
        }
    }

    /**
     * 简历 → 职位向量推荐（{@code POST /api/ai/matching/recommend}）。
     *
     * @param queryId   简历 id（sourceType=RESUME 的向量主键，可空）
     * @param queryText 查询文本（可空，queryId 取不到向量时由 AI 侧兜底）
     * @param city      期望城市（可空）
     * @param topK      返回条数（可空）
     * @return 按相似度降序的职位 id 列表；任何异常 / 非 2xx / 业务失败返回空列表
     */
    public List<Long> recommendJobs(String queryId, String queryText, String city, Integer topK) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("sourceType", TYPE_RESUME);
            if (queryId != null && !queryId.isBlank()) {
                body.put("queryId", queryId);
            }
            if (queryText != null && !queryText.isBlank()) {
                body.put("queryText", queryText);
            }
            body.put("targetType", TYPE_JOB);
            if (topK != null && topK > 0) {
                body.put("topK", topK);
            }
            if (city != null && !city.isBlank()) {
                body.put("city", city);
            }
            String raw = vectorRestClient.post()
                    .uri("/api/ai/matching/recommend")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            return parseRecommendedIds(raw);
        } catch (Exception ex) {
            log.warn("AI 职位向量推荐失败，忽略: {}", ex.toString());
            return List.of();
        }
    }

    // ------------------------------------------------------------------ 文本 / 解析

    /**
     * 职位向量文本（M8_CONTRACTS §5.3）：
     * {@code title + "\n" + category + " " + city + " " + experience + " " + education + "\n" + skills(逗号) + "\n" + description(截断 1500)}。
     */
    static String buildJobText(Job job) {
        String title = nullToEmpty(job.title());
        String head = nullToEmpty(job.category()) + " " + nullToEmpty(job.city()) + " "
                + nullToEmpty(job.experience()) + " " + nullToEmpty(job.education());
        String skills = skillsText(job.profile());
        String description = nullToEmpty(job.description());
        if (description.length() > DESCRIPTION_MAX_LENGTH) {
            description = description.substring(0, DESCRIPTION_MAX_LENGTH);
        }
        String text = title + "\n" + head + "\n" + skills + "\n" + description;
        return text.length() > TEXT_MAX_LENGTH ? text.substring(0, TEXT_MAX_LENGTH) : text;
    }

    private static String skillsText(JsonNode profile) {
        if (profile == null || !profile.isObject()) {
            return "";
        }
        JsonNode skillsNode = profile.path("skills");
        if (!skillsNode.isArray()) {
            return "";
        }
        List<String> skills = new ArrayList<>();
        for (JsonNode skill : skillsNode) {
            if (skill != null && skill.isTextual()) {
                String text = skill.asText().trim();
                if (!text.isEmpty()) {
                    skills.add(text);
                }
            }
        }
        return String.join(",", skills);
    }

    private boolean isSuccess(String raw) {
        try {
            JsonNode node = objectMapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            if (node == null || !node.isObject()) {
                return false;
            }
            if (node.has("code")) {
                JsonNode code = node.get("code");
                return code != null && code.canConvertToInt() && code.asInt() == 0;
            }
            return true;
        } catch (Exception ex) {
            log.warn("解析 AI 向量写入响应失败: {}", ex.toString());
            return false;
        }
    }

    List<Long> parseRecommendedIds(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(raw);
            if (root == null || !root.isObject()) {
                return List.of();
            }
            if (root.has("code")) {
                JsonNode code = root.get("code");
                if (code == null || !code.canConvertToInt() || code.asInt() != 0) {
                    return List.of();
                }
            }
            JsonNode items = root.path("items");
            if (!items.isArray()) {
                items = root.path("data").path("items");
            }
            if (!items.isArray()) {
                return List.of();
            }
            List<Long> ids = new ArrayList<>();
            Set<Long> seen = new HashSet<>();
            for (JsonNode item : items) {
                if (item == null || !item.isObject()) {
                    continue;
                }
                JsonNode idNode = item.hasNonNull("id") ? item.get("id") : item.get("_id");
                if (idNode == null || idNode.isNull()) {
                    continue;
                }
                Long id = parseLongOrNull(idNode.asText(""));
                if (id != null && id > 0 && seen.add(id)) {
                    ids.add(id);
                }
            }
            return List.copyOf(ids);
        } catch (Exception ex) {
            log.warn("解析 AI 向量推荐响应失败，忽略: {}", ex.toString());
            return List.of();
        }
    }

    private static Long parseLongOrNull(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
