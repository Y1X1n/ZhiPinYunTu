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
     * @return 简历意向；无简历 / 意向技能与画像文本全为空 / 服务不可用时返回 {@link Optional#empty()}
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
            String resumeId = textOrNull(chosen.get("id"));
            if (resumeId == null) {
                resumeId = textOrNull(chosen.get("_id"));
            }
            String profileText = buildProfileText(chosen, skills, city, category);
            // 仅当意向 / 技能 / 画像文本（selfEvaluation / 经历 / 项目）全部为空时才视为无意向简历；
            // profile-only 简历（无 intent/skills 但有 selfEvaluation / 经历）仍走向量召回
            if (city == null && category == null && skills.isEmpty() && profileText == null) {
                return Optional.empty();
            }
            return Optional.of(new ResumeIntent(city, category, List.copyOf(skills), resumeId, profileText));
        } catch (Exception ex) {
            log.debug("解析 resume-service 响应失败，视为无简历: {}", ex.toString());
            return Optional.empty();
        }
    }

    /**
     * 推荐向量查询文本（M8_CONTRACTS §5.3）：技能 + 求职意向 + 自我评价 + 最近一段经历 / 项目摘要（总长 ≤1500）。
     */
    static String buildProfileText(JsonNode resume, List<String> skills, String city, String category) {
        List<String> parts = new ArrayList<>();
        if (skills != null && !skills.isEmpty()) {
            parts.add("技能：" + String.join("、", skills));
        }
        StringBuilder intentPart = new StringBuilder();
        if (category != null) {
            intentPart.append(category);
        }
        if (city != null) {
            if (intentPart.length() > 0) {
                intentPart.append(' ');
            }
            intentPart.append(city);
        }
        if (intentPart.length() > 0) {
            parts.add("求职意向：" + intentPart);
        }
        String selfEvaluation = textOrNull(resume.get("selfEvaluation"));
        if (selfEvaluation != null) {
            parts.add("自我评价：" + truncate(selfEvaluation, 500));
        }
        JsonNode experiences = resume.path("experiences");
        if (experiences.isArray() && !experiences.isEmpty()) {
            JsonNode experience = latestByStartDate(experiences);
            String text = joinNonBlank(" ", textOrNull(experience.get("company")),
                    textOrNull(experience.get("title")),
                    truncate(textOrNull(experience.get("description")), 300));
            if (text != null) {
                parts.add("工作经历：" + text);
            }
        }
        JsonNode projects = resume.path("projects");
        if (projects.isArray() && !projects.isEmpty()) {
            JsonNode project = latestByStartDate(projects);
            String text = joinNonBlank(" ", textOrNull(project.get("name")),
                    textOrNull(project.get("role")),
                    truncate(textOrNull(project.get("description")), 300));
            if (text != null) {
                parts.add("项目经历：" + text);
            }
        }
        if (parts.isEmpty()) {
            return null;
        }
        return truncate(String.join("\n", parts), 1500);
    }

    /**
     * 取「最近一段」经历 / 项目：按 {@code startDate} 字符串降序选最新（ISO {@code yyyy-MM} 可直接字典序比较）；
     * 缺失 {@code startDate} 的条目让位于带日期的条目，全部缺失时回退首个。
     */
    private static JsonNode latestByStartDate(JsonNode items) {
        JsonNode best = items.get(0);
        String bestStart = textOrNull(best.get("startDate"));
        for (int i = 1; i < items.size(); i++) {
            JsonNode candidate = items.get(i);
            String start = textOrNull(candidate.get("startDate"));
            if (start == null) {
                continue;
            }
            if (bestStart == null || start.compareTo(bestStart) > 0) {
                best = candidate;
                bestStart = start;
            }
        }
        return best;
    }

    private static String joinNonBlank(String separator, String... values) {
        StringBuilder sb = new StringBuilder();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(separator);
            }
            sb.append(value.trim());
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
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
     * @param resumeId         简历 id（向量召回 queryId，M8_CONTRACTS §5.3；旧调用可缺省为 null）
     * @param profileText      推荐向量查询文本（skills + intent + selfEvaluation + 最近一段经历 / 项目摘要；可缺省为 null）
     */
    public record ResumeIntent(String expectedCity, String expectedCategory, List<String> skills,
                               String resumeId, String profileText) {

        /**
         * 兼容旧构造（无向量字段）。
         */
        public ResumeIntent(String expectedCity, String expectedCategory, List<String> skills) {
            this(expectedCity, expectedCategory, skills, null, null);
        }
    }
}
