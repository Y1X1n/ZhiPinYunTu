package com.zhipinyuntu.job.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.dto.JobCard;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JobSearchService 单测（不依赖 ES）：搜索 / 推荐查询 DSL 构造（status=PUBLISHED 过滤、multi_match 字段权重、
 * 精确 term、薪资区间 + 面议保留、排序）与命中解析、文档构造、索引 mapping。
 */
class JobSearchServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final JobSearchService service = new JobSearchService(null, objectMapper);

    private JsonNode parse(String raw) {
        try {
            return objectMapper.readTree(raw);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static boolean containsTerm(JsonNode filter, String field, String value) {
        for (JsonNode node : filter) {
            JsonNode term = node.path("term");
            if (term.has(field) && value.equals(term.get(field).asText())) {
                return true;
            }
        }
        return false;
    }

    @Test
    void buildSearchBody_allFiltersAndRelevanceSort() {
        JobSearchQuery query = new JobSearchQuery("Java", "上海", "技术", "FULL_TIME", 15000, 30000,
                "3-5年", "本科", JobSearchQuery.SORT_RELEVANCE, 2, 5);

        ObjectNode body = service.buildSearchBody(query);

        assertThat(body.path("from").asInt()).isEqualTo(5);
        assertThat(body.path("size").asInt()).isEqualTo(5);
        assertThat(body.path("track_total_hits").asBoolean()).isTrue();

        JsonNode bool = body.path("query").path("bool");
        JsonNode filter = bool.path("filter");
        assertThat(containsTerm(filter, "status", "PUBLISHED")).isTrue();
        assertThat(containsTerm(filter, "city", "上海")).isTrue();
        assertThat(containsTerm(filter, "category", "技术")).isTrue();
        assertThat(containsTerm(filter, "workType", "FULL_TIME")).isTrue();
        assertThat(containsTerm(filter, "experience", "3-5年")).isTrue();
        assertThat(containsTerm(filter, "education", "本科")).isTrue();

        // 薪资区间：salaryMax >= 15000 AND salaryMin <= 30000，或面议，或未填薪资
        JsonNode salaryBool = null;
        for (JsonNode node : filter) {
            if (node.path("bool").has("should")) {
                salaryBool = node.path("bool");
            }
        }
        assertThat(salaryBool).isNotNull();
        JsonNode should = salaryBool.path("should");
        assertThat(should).hasSize(4);
        assertThat(should.get(0).path("range").path("salaryMax").path("gte").asInt()).isEqualTo(15000);
        assertThat(should.get(1).path("range").path("salaryMin").path("lte").asInt()).isEqualTo(30000);
        assertThat(should.get(2).path("term").path("salaryNegotiable").asBoolean()).isTrue();
        assertThat(should.get(3).path("bool").path("must_not").get(0).path("exists").path("field").asText())
                .isEqualTo("salaryMin");
        assertThat(salaryBool.path("minimum_should_match").asInt()).isEqualTo(1);

        // keyword multi_match：title^3 / description / companyName
        JsonNode multiMatch = bool.path("must").get(0).path("multi_match");
        assertThat(multiMatch.path("query").asText()).isEqualTo("Java");
        assertThat(multiMatch.path("fields").toString()).isEqualTo("[\"title^3\",\"description\",\"companyName\"]");

        // relevance：_score desc + createdAt desc
        JsonNode sort = body.path("sort");
        assertThat(sort).hasSize(2);
        assertThat(sort.get(0).path("_score").path("order").asText()).isEqualTo("desc");
        assertThat(sort.get(1).path("createdAt").path("order").asText()).isEqualTo("desc");
    }

    @Test
    void buildSearchBody_noKeywordLatestSort_onlyCreatedAtDesc() {
        JobSearchQuery query = new JobSearchQuery(null, null, null, null, null, null, null, null,
                JobSearchQuery.SORT_LATEST, 1, 10);

        ObjectNode body = service.buildSearchBody(query);

        JsonNode bool = body.path("query").path("bool");
        assertThat(bool.has("must")).isFalse();
        assertThat(bool.path("filter")).hasSize(1);
        assertThat(containsTerm(bool.path("filter"), "status", "PUBLISHED")).isTrue();
        JsonNode sort = body.path("sort");
        assertThat(sort).hasSize(1);
        assertThat(sort.get(0).path("createdAt").path("order").asText()).isEqualTo("desc");
        assertThat(body.path("sort").toString()).doesNotContain("_score");
    }

    @Test
    void buildSearchBody_relevanceWithoutKeyword_fallsBackToCreatedAt() {
        JobSearchQuery query = new JobSearchQuery("  ", null, null, null, null, null, null, null,
                JobSearchQuery.SORT_RELEVANCE, 1, 10);

        ObjectNode body = service.buildSearchBody(query);

        assertThat(body.path("sort")).hasSize(1);
        assertThat(body.path("sort").get(0).path("createdAt").path("order").asText()).isEqualTo("desc");
    }

    @Test
    void buildSearchBody_salaryMinOnly_hasThreeShouldClauses() {
        JobSearchQuery query = new JobSearchQuery(null, null, null, null, 20000, null, null, null,
                JobSearchQuery.SORT_LATEST, 1, 10);

        ObjectNode body = service.buildSearchBody(query);

        JsonNode salaryBool = null;
        for (JsonNode node : body.path("query").path("bool").path("filter")) {
            if (node.path("bool").has("should")) {
                salaryBool = node.path("bool");
            }
        }
        assertThat(salaryBool).isNotNull();
        JsonNode should = salaryBool.path("should");
        assertThat(should).hasSize(3);
        assertThat(should.get(0).path("range").path("salaryMax").path("gte").asInt()).isEqualTo(20000);
        assertThat(should.get(1).path("term").path("salaryNegotiable").asBoolean()).isTrue();
    }

    @Test
    void buildSearchBody_noSalary_noSalaryShouldClause() {
        JobSearchQuery query = new JobSearchQuery("Java", null, null, null, null, null, null, null,
                JobSearchQuery.SORT_LATEST, 1, 10);

        ObjectNode body = service.buildSearchBody(query);

        for (JsonNode node : body.path("query").path("bool").path("filter")) {
            assertThat(node.path("bool").has("should")).isFalse();
        }
    }

    @Test
    void buildRecommendBody_withCityAndIntentText() {
        ObjectNode body = service.buildRecommendBody("上海", "Java开发 Java", 10);

        assertThat(body.path("from").asInt()).isZero();
        assertThat(body.path("size").asInt()).isEqualTo(10);
        JsonNode bool = body.path("query").path("bool");
        assertThat(containsTerm(bool.path("filter"), "status", "PUBLISHED")).isTrue();
        assertThat(containsTerm(bool.path("filter"), "city", "上海")).isTrue();
        JsonNode multiMatch = bool.path("must").get(0).path("multi_match");
        assertThat(multiMatch.path("query").asText()).isEqualTo("Java开发 Java");
        assertThat(multiMatch.path("fields").toString()).isEqualTo("[\"title^3\",\"category^2\",\"description\"]");
        JsonNode sort = body.path("sort");
        assertThat(sort).hasSize(2);
        assertThat(sort.get(0).path("_score").path("order").asText()).isEqualTo("desc");
        assertThat(sort.get(1).path("createdAt").path("order").asText()).isEqualTo("desc");
    }

    @Test
    void buildRecommendBody_cityOnly_sortsByCreatedAt() {
        ObjectNode body = service.buildRecommendBody("北京", null, 5);

        JsonNode bool = body.path("query").path("bool");
        assertThat(containsTerm(bool.path("filter"), "city", "北京")).isTrue();
        assertThat(bool.has("must")).isFalse();
        JsonNode sort = body.path("sort");
        assertThat(sort).hasSize(1);
        assertThat(sort.get(0).path("createdAt").path("order").asText()).isEqualTo("desc");
    }

    @Test
    void parseHits_mapsSourceFieldsToCards() {
        JsonNode resp = parse("""
                {
                  "hits": {
                    "total": {"value": 2, "relation": "eq"},
                    "hits": [
                      {"_id": "1001", "_source": {
                          "id": 1001, "title": "Java后端开发工程师", "companyId": 7, "companyName": "某某科技",
                          "city": "上海", "category": "技术", "workType": "FULL_TIME",
                          "salaryMin": 15000, "salaryMax": 25000, "salaryNegotiable": false,
                          "experience": "3-5年", "education": "本科", "createdAt": "2026-12-20T10:00:00+08:00"}},
                      {"_id": "1002", "_source": {
                          "title": "前端开发工程师", "companyId": 8, "companyName": "另一家公司",
                          "city": "北京", "salaryNegotiable": true}}
                    ]
                  }
                }
                """);

        JobSearchService.SearchPage page = service.parseHits(resp);

        assertThat(page.total()).isEqualTo(2);
        assertThat(page.items()).hasSize(2);
        JobCard first = page.items().get(0);
        assertThat(first.id()).isEqualTo(1001L);
        assertThat(first.title()).isEqualTo("Java后端开发工程师");
        assertThat(first.companyId()).isEqualTo(7L);
        assertThat(first.salaryMin()).isEqualTo(15000);
        assertThat(first.salaryMax()).isEqualTo(25000);
        assertThat(first.salaryNegotiable()).isFalse();
        assertThat(first.createdAt()).isEqualTo(OffsetDateTime.parse("2026-12-20T10:00:00+08:00"));
        JobCard second = page.items().get(1);
        assertThat(second.id()).isEqualTo(1002L);
        assertThat(second.salaryMin()).isNull();
        assertThat(second.salaryNegotiable()).isTrue();
        assertThat(second.createdAt()).isNull();
    }

    @Test
    void parseHits_emptyHits_returnsZeroTotal() {
        JobSearchService.SearchPage page = service.parseHits(parse("{\"hits\":{\"total\":{\"value\":0},\"hits\":[]}}"));

        assertThat(page.total()).isZero();
        assertThat(page.items()).isEmpty();
    }

    @Test
    void toDocument_containsAllContractFields() {
        OffsetDateTime now = OffsetDateTime.parse("2026-12-20T10:00:00+08:00");
        Job job = new Job(1001L, 42L, 7L, "某某科技", "Java后端开发工程师", "技术", "上海", "FULL_TIME",
                15000, 25000, false, "3-5年", "本科", 2, "负责后端开发", null, JobStatus.PUBLISHED, null,
                null, null, 10, 3, 1, now, now);

        Map<String, Object> doc = service.toDocument(job);

        assertThat(doc).containsEntry("id", 1001L)
                .containsEntry("title", "Java后端开发工程师")
                .containsEntry("category", "技术")
                .containsEntry("city", "上海")
                .containsEntry("workType", "FULL_TIME")
                .containsEntry("salaryMin", 15000)
                .containsEntry("salaryMax", 25000)
                .containsEntry("salaryNegotiable", false)
                .containsEntry("experience", "3-5年")
                .containsEntry("education", "本科")
                .containsEntry("description", "负责后端开发")
                .containsEntry("companyId", 7L)
                .containsEntry("companyName", "某某科技")
                .containsEntry("status", "PUBLISHED")
                .containsEntry("createdAt", "2026-12-20T10:00:00+08:00");
    }

    @Test
    void indexDefinition_usesKeywordForExactFiltersAndTextForFullText() {
        ObjectNode def = service.indexDefinition();

        JsonNode props = def.path("mappings").path("properties");
        assertThat(props.path("title").path("type").asText()).isEqualTo("text");
        assertThat(props.path("description").path("type").asText()).isEqualTo("text");
        assertThat(props.path("companyName").path("type").asText()).isEqualTo("text");
        assertThat(props.path("city").path("type").asText()).isEqualTo("keyword");
        assertThat(props.path("category").path("type").asText()).isEqualTo("keyword");
        assertThat(props.path("workType").path("type").asText()).isEqualTo("keyword");
        assertThat(props.path("experience").path("type").asText()).isEqualTo("keyword");
        assertThat(props.path("education").path("type").asText()).isEqualTo("keyword");
        assertThat(props.path("status").path("type").asText()).isEqualTo("keyword");
        assertThat(props.path("salaryMin").path("type").asText()).isEqualTo("integer");
        assertThat(props.path("salaryMax").path("type").asText()).isEqualTo("integer");
        assertThat(props.path("salaryNegotiable").path("type").asText()).isEqualTo("boolean");
        assertThat(props.path("createdAt").path("type").asText()).isEqualTo("date");
        assertThat(def.path("settings").path("number_of_replicas").asInt()).isZero();
    }
}
