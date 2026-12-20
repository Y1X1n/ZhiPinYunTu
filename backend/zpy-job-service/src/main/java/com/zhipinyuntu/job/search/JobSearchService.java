package com.zhipinyuntu.job.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.dto.JobCard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 职位 Elasticsearch 检索（索引 {@code zpy_jobs}，M1_CONTRACTS §4）。
 *
 * <ul>
 *   <li>索引文档 id = jobId；仅 {@code PUBLISHED} 写入索引（暂停 / 下线 / 驳回时删除文档），
 *       搜索固定过滤 {@code status=PUBLISHED}；</li>
 *   <li>索引文档写入 / 删除使用 {@code refresh=wait_for}，保证状态变更后搜索秒级可见；</li>
 *   <li>首次访问自动创建索引（显式 mapping：城市/类别等为 keyword 精确过滤，title/description/companyName 为 text 全文检索）；</li>
 *   <li>ES 任何异常只记日志并返回 {@link Optional#empty()}，由调用方回退 PostgreSQL 简单查询。</li>
 * </ul>
 *
 * <p>薪资区间过滤策略：职位 {@code salaryMax ≥ salaryMin} 且 {@code salaryMin ≤ salaryMax}；
 * 「面议」职位（{@code salaryNegotiable=true} 或未填写薪资）不受薪资区间过滤影响，始终保留。</p>
 *
 * <p>说明：ES 访问使用 Spring {@link RestClient} 直接调用 REST API（JSON 由 Jackson 构造 / 解析），
 * 避免依赖特定版本 ES Java Client 的 DSL API；spring-boot-starter-data-elasticsearch 提供 ES 自动装配。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class JobSearchService {

    /** ES 职位索引名（M1_CONTRACTS §4）。 */
    public static final String INDEX_NAME = "zpy_jobs";

    private static final Logger log = LoggerFactory.getLogger(JobSearchService.class);

    private final RestClient esRestClient;
    private final ObjectMapper objectMapper;

    private volatile boolean indexReady;

    public JobSearchService(@Qualifier("esRestClient") RestClient esRestClient, ObjectMapper objectMapper) {
        this.esRestClient = esRestClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 写入 / 更新职位文档（仅 PUBLISHED 调用；失败只记日志不抛出，PG 为唯一事实来源）。
     */
    public void index(Job job) {
        try {
            ensureIndex();
            Map<String, Object> doc = toDocument(job);
            esRestClient.put()
                    .uri("/" + INDEX_NAME + "/_doc/" + job.id() + "?refresh=wait_for")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(doc)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            log.error("ES 索引职位文档失败 jobId={}: {}", job.id(), ex.toString());
        }
    }

    /**
     * 删除职位文档（暂停 / 下线 / 驳回时调用；文档不存在视为成功）。
     */
    public void delete(long jobId) {
        try {
            ensureIndex();
            esRestClient.delete()
                    .uri("/" + INDEX_NAME + "/_doc/" + jobId + "?refresh=wait_for")
                    .retrieve()
                    .toBodilessEntity();
        } catch (HttpClientErrorException.NotFound ignored) {
            // 文档不存在：幂等成功
        } catch (Exception ex) {
            log.warn("ES 删除职位文档失败 jobId={}: {}", jobId, ex.toString());
        }
    }

    /**
     * 公开搜索（仅 PUBLISHED）。
     *
     * @return 命中结果；ES 不可用 / 异常时返回 {@link Optional#empty()}（调用方回退 PG）
     */
    public Optional<SearchPage> search(JobSearchQuery query) {
        try {
            ensureIndex();
            ObjectNode body = buildSearchBody(query);
            JsonNode resp = sendJson(HttpMethod.POST, "/" + INDEX_NAME + "/_search", body);
            return Optional.of(parseHits(resp));
        } catch (Exception ex) {
            log.warn("ES 职位搜索失败，回退 PG 查询: {}", ex.toString());
            return Optional.empty();
        }
    }

    /**
     * 推荐查询（仅 PUBLISHED）：意向城市精确过滤 + 意向职位/技能 multi_match（title^3 / category^2 / description）。
     *
     * @param city  意向城市（可空）
     * @param text  意向职位 + 技能拼接文本（可空；为空时按最新排序）
     * @param limit 返回条数（已归一）
     * @return 命中职位；ES 异常时返回 {@link Optional#empty()}
     */
    public Optional<List<JobCard>> recommend(String city, String text, int limit) {
        try {
            ensureIndex();
            ObjectNode body = buildRecommendBody(city, text, limit);
            JsonNode resp = sendJson(HttpMethod.POST, "/" + INDEX_NAME + "/_search", body);
            return Optional.of(parseHits(resp).items());
        } catch (Exception ex) {
            log.warn("ES 推荐查询失败，回退 PG 查询: {}", ex.toString());
            return Optional.empty();
        }
    }

    // ------------------------------------------------------------------ 查询构造（包内可见，便于单测）

    ObjectNode buildSearchBody(JobSearchQuery query) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("from", (query.page() - 1) * query.pageSize());
        root.put("size", query.pageSize());
        root.put("track_total_hits", true);

        ObjectNode bool = root.putObject("query").putObject("bool");
        ArrayNode filter = bool.putArray("filter");
        addTerm(filter, "status", "PUBLISHED");
        addTerm(filter, "city", query.city());
        addTerm(filter, "category", query.category());
        addTerm(filter, "workType", query.workType());
        addTerm(filter, "experience", query.experience());
        addTerm(filter, "education", query.education());
        addSalaryFilter(filter, query.salaryMin(), query.salaryMax());

        String keyword = trimToNull(query.keyword());
        if (keyword != null) {
            ObjectNode multiMatch = bool.putArray("must").addObject().putObject("multi_match");
            multiMatch.put("query", keyword);
            multiMatch.putArray("fields").add("title^3").add("description").add("companyName");
        }

        ArrayNode sort = root.putArray("sort");
        if (JobSearchQuery.SORT_RELEVANCE.equalsIgnoreCase(query.sort()) && keyword != null) {
            sort.addObject().putObject("_score").put("order", "desc");
        }
        sort.addObject().putObject("createdAt").put("order", "desc");
        return root;
    }

    ObjectNode buildRecommendBody(String city, String text, int limit) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("from", 0);
        root.put("size", limit);
        root.put("track_total_hits", false);

        ObjectNode bool = root.putObject("query").putObject("bool");
        ArrayNode filter = bool.putArray("filter");
        addTerm(filter, "status", "PUBLISHED");
        addTerm(filter, "city", city);

        String intentText = trimToNull(text);
        if (intentText != null) {
            ObjectNode multiMatch = bool.putArray("must").addObject().putObject("multi_match");
            multiMatch.put("query", intentText);
            multiMatch.putArray("fields").add("title^3").add("category^2").add("description");
        }

        ArrayNode sort = root.putArray("sort");
        if (intentText != null) {
            sort.addObject().putObject("_score").put("order", "desc");
        }
        sort.addObject().putObject("createdAt").put("order", "desc");
        return root;
    }

    private static void addTerm(ArrayNode filter, String field, String value) {
        if (value != null && !value.isBlank()) {
            filter.addObject().putObject("term").put(field, value.trim());
        }
    }

    /**
     * 薪资区间过滤：职位的 salary_max ≥ 请求 salaryMin 且 salary_min ≤ 请求 salaryMax；
     * 面议（salaryNegotiable=true）或未填写薪资（无 salaryMin）的职位始终保留。
     */
    private static void addSalaryFilter(ArrayNode filter, Integer salaryMin, Integer salaryMax) {
        if (salaryMin == null && salaryMax == null) {
            return;
        }
        ObjectNode salaryBool = filter.addObject().putObject("bool");
        ArrayNode should = salaryBool.putArray("should");
        if (salaryMin != null) {
            should.addObject().putObject("range").putObject("salaryMax").put("gte", salaryMin);
        }
        if (salaryMax != null) {
            should.addObject().putObject("range").putObject("salaryMin").put("lte", salaryMax);
        }
        should.addObject().putObject("term").put("salaryNegotiable", true);
        should.addObject().putObject("bool").putArray("must_not")
                .addObject().putObject("exists").put("field", "salaryMin");
        salaryBool.put("minimum_should_match", 1);
    }

    // ------------------------------------------------------------------ 响应解析

    SearchPage parseHits(JsonNode resp) {
        JsonNode hitsNode = resp.path("hits");
        long total = hitsNode.path("total").path("value").asLong(0L);
        List<JobCard> items = new ArrayList<>();
        for (JsonNode hit : hitsNode.path("hits")) {
            JsonNode src = hit.path("_source");
            long id = src.hasNonNull("id") ? src.get("id").asLong() : parseLongOrZero(hit.path("_id").asText(""));
            items.add(new JobCard(
                    id,
                    textOrNull(src.get("title")),
                    src.path("companyId").asLong(0L),
                    textOrNull(src.get("companyName")),
                    textOrNull(src.get("city")),
                    textOrNull(src.get("category")),
                    textOrNull(src.get("workType")),
                    intOrNull(src.get("salaryMin")),
                    intOrNull(src.get("salaryMax")),
                    src.path("salaryNegotiable").asBoolean(false),
                    textOrNull(src.get("experience")),
                    textOrNull(src.get("education")),
                    parseTime(src.get("createdAt"))));
        }
        return new SearchPage(total, items);
    }

    Map<String, Object> toDocument(Job job) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", job.id());
        doc.put("title", job.title());
        doc.put("category", job.category());
        doc.put("city", job.city());
        doc.put("workType", job.workType());
        doc.put("salaryMin", job.salaryMin());
        doc.put("salaryMax", job.salaryMax());
        doc.put("salaryNegotiable", job.salaryNegotiable());
        doc.put("experience", job.experience());
        doc.put("education", job.education());
        doc.put("description", job.description());
        doc.put("companyId", job.companyId());
        doc.put("companyName", job.companyName());
        doc.put("status", job.status().name());
        doc.put("createdAt", job.createdAt() == null ? null
                : DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(job.createdAt()));
        return doc;
    }

    ObjectNode indexDefinition() {
        ObjectNode root = objectMapper.createObjectNode();
        ObjectNode settings = root.putObject("settings");
        settings.put("number_of_shards", 1);
        settings.put("number_of_replicas", 0);
        ObjectNode props = root.putObject("mappings").putObject("properties");
        props.putObject("id").put("type", "long");
        props.putObject("title").put("type", "text");
        props.putObject("category").put("type", "keyword");
        props.putObject("city").put("type", "keyword");
        props.putObject("workType").put("type", "keyword");
        props.putObject("salaryMin").put("type", "integer");
        props.putObject("salaryMax").put("type", "integer");
        props.putObject("salaryNegotiable").put("type", "boolean");
        props.putObject("experience").put("type", "keyword");
        props.putObject("education").put("type", "keyword");
        props.putObject("description").put("type", "text");
        props.putObject("companyId").put("type", "long");
        props.putObject("companyName").put("type", "text");
        props.putObject("status").put("type", "keyword");
        props.putObject("createdAt").put("type", "date");
        return root;
    }

    // ------------------------------------------------------------------ ES HTTP 基础

    private JsonNode sendJson(HttpMethod method, String path, ObjectNode body) throws Exception {
        String raw = esRestClient.method(method)
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);
        return objectMapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
    }

    /**
     * 惰性确保索引存在（首次访问时 HEAD 探测，不存在则创建）。
     */
    private void ensureIndex() {
        if (indexReady) {
            return;
        }
        synchronized (this) {
            if (indexReady) {
                return;
            }
            try {
                boolean exists;
                try {
                    esRestClient.head().uri("/" + INDEX_NAME).retrieve().toBodilessEntity();
                    exists = true;
                } catch (HttpClientErrorException.NotFound e) {
                    exists = false;
                }
                if (!exists) {
                    try {
                        esRestClient.put()
                                .uri("/" + INDEX_NAME)
                                .contentType(MediaType.APPLICATION_JSON)
                                .body(indexDefinition())
                                .retrieve()
                                .toBodilessEntity();
                    } catch (HttpClientErrorException e) {
                        // 并发创建：索引已存在视为成功
                        if (!e.getResponseBodyAsString().contains("resource_already_exists_exception")) {
                            throw e;
                        }
                    }
                }
                indexReady = true;
            } catch (Exception ex) {
                log.warn("ES 确保索引 {} 存在失败（稍后重试）: {}", INDEX_NAME, ex.toString());
            }
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText("");
        return text.isEmpty() ? null : text;
    }

    private static Integer intOrNull(JsonNode node) {
        if (node == null || node.isNull() || !node.isNumber()) {
            return null;
        }
        return node.asInt();
    }

    private static long parseLongOrZero(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private static OffsetDateTime parseTime(JsonNode node) {
        String text = textOrNull(node);
        if (text == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text);
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 搜索命中结果。
     *
     * @param total 命中总数
     * @param items 当前页职位卡片
     */
    public record SearchPage(long total, List<JobCard> items) {
    }
}
