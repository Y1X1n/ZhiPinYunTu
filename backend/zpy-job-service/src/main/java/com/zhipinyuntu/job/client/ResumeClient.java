package com.zhipinyuntu.job.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * resume-service 客户端（M1_CONTRACTS §4 推荐：{@code GET /api/resume/resumes/mine}）。
 *
 * <p>resume-service 与其他服务并行建设，可能不可用 / 404 / 超时：任何非 2xx 或异常一律视为「无简历」，
 * 由推荐逻辑降级为最新职位（strategy=LATEST），不得影响首页推荐可用性。超时 3s。</p>
 *
 * <p>响应解析兼容 {@code Result<List<Resume>>} 与 {@code Result<PageResult<Resume>>} 两种列表包装，
 * 默认简历取 {@code isDefault=true}，否则取第一份。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class ResumeClient {

    private static final Logger log = LoggerFactory.getLogger(ResumeClient.class);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public ResumeClient(@Qualifier("resumeRestClient") RestClient restClient, ObjectMapper objectMapper) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 获取当前求职者默认简历的求职意向与技能。
     *
     * @param authorization 当前 SEEKER 请求的 Authorization 头（原样转发）
     * @return 简历意向；无简历 / 无意向无技能 / 服务不可用时返回 {@link Optional#empty()}
     */
    public Optional<ResumeIntent> fetchDefaultResumeIntent(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return Optional.empty();
        }
        try {
            String raw = restClient.get()
                    .uri("/api/resume/resumes/mine")
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(String.class);
            return parseResumeIntent(raw);
        } catch (Exception ex) {
            log.debug("调用 resume-service 获取简历失败，降级为最新职位推荐: {}", ex.toString());
            return Optional.empty();
        }
    }

    Optional<ResumeIntent> parseResumeIntent(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode root = objectMapper.readTree(raw);
            if (root.path("code").asInt(-1) != 0) {
                return Optional.empty();
            }
            JsonNode data = root.path("data");
            JsonNode list = data.isArray() ? data : data.path("items");
            if (!list.isArray() || list.isEmpty()) {
                return Optional.empty();
            }
            JsonNode chosen = null;
            for (JsonNode resume : list) {
                if (resume.path("isDefault").asBoolean(false)) {
                    chosen = resume;
                    break;
                }
            }
            if (chosen == null) {
                chosen = list.get(0);
            }
            JsonNode intent = chosen.path("intent");
            String city = textOrNull(intent.get("expectedCity"));
            String category = textOrNull(intent.get("expectedCategory"));
            List<String> skills = new ArrayList<>();
            JsonNode skillsNode = chosen.path("skills");
            if (skillsNode.isArray()) {
                for (JsonNode skill : skillsNode) {
                    String text = skill.asText("").trim();
                    if (!text.isEmpty()) {
                        skills.add(text);
                    }
                }
            }
            if (city == null && category == null && skills.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new ResumeIntent(city, category, List.copyOf(skills)));
        } catch (Exception ex) {
            log.debug("解析 resume-service 响应失败，视为无简历: {}", ex.toString());
            return Optional.empty();
        }
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        String text = node.asText().trim();
        return text.isEmpty() ? null : text;
    }

    /**
     * 默认简历意向（推荐查询输入）。
     *
     * @param expectedCity     意向城市
     * @param expectedCategory 意向职位
     * @param skills           技能标签
     */
    public record ResumeIntent(String expectedCity, String expectedCategory, List<String> skills) {
    }
}
