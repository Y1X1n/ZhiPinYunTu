package com.zhipinyuntu.resume.client;

import com.zhipinyuntu.common.auth.AuthInterceptor;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.resume.domain.Education;
import com.zhipinyuntu.resume.domain.Experience;
import com.zhipinyuntu.resume.domain.Intent;
import com.zhipinyuntu.resume.domain.Project;
import com.zhipinyuntu.resume.domain.ResumeDocument;
import com.zhipinyuntu.resume.domain.ResumeVisibility;
import com.zhipinyuntu.resume.error.ResumeErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 服务客户端（M1_CONTRACTS §5 / §8：简历诊断 AI-PRS-02、附件解析 AI-PRS-01；M8 契约 §6 / §11.2：简历向量同步与召回）。
 *
 * <p>诊断 / 解析：连接超时 5s、读取超时 100s（AI 服务内部对 DeepSeek 有 60s 读超时 + 最多 1 次重试）。
 * 任何失败（连接 / 超时 / 非 2xx / 返回结构不合法）统一映射为：诊断 → 41003，解析 → 41004。
 * 日志只记录状态与异常摘要，不记录简历正文。</p>
 *
 * <p>向量相关（{@link #embedResume} / {@link #removeResume} / {@link #recommendResumes}）：使用短超时 RestClient
 * （连接 1s / 读取 8s），并携带请求头 {@code X-Internal-Token}（AI 服务校验 {@code INTERNAL_TOKEN}，
 * 缺失 / 不符 403）；任何失败（连接 / 超时 / 非 2xx / 返回结构不合法）一律吞掉并记日志，返回 void / 空列表，
 * 不阻塞主流程。日志不打印内部 Token。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class AiClient {

    private static final Logger log = LoggerFactory.getLogger(AiClient.class);

    /** AI 服务连接超时（毫秒）。 */
    static final int CONNECT_TIMEOUT_MS = 5_000;
    /** AI 服务读取超时（毫秒）：覆盖 AI 内部 DeepSeek 读超时 60s 与重试。 */
    static final int READ_TIMEOUT_MS = 100_000;
    /** 向量接口连接超时（毫秒）：短超时，不可用时不阻塞主流程。 */
    static final int VECTOR_CONNECT_TIMEOUT_MS = 1_000;
    /** 向量接口读取超时（毫秒）：本地 embedding + Milvus 检索为毫秒级，8s 足够。 */
    static final int VECTOR_READ_TIMEOUT_MS = 8_000;

    /** 简历向量文本最大长度（M8 契约 §6：截断 1500）。 */
    static final int MAX_EMBED_TEXT_LENGTH = 1_500;
    /** 向量标量字段（city / category）最大长度（AI 服务 ShortField 校验 ≤100）。 */
    static final int MAX_SCALAR_FIELD_LENGTH = 100;

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final RestClient restClient;
    private final RestClient vectorRestClient;
    private final String internalToken;

    public AiClient(@Value("${zpy.ai-service-url:http://127.0.0.1:8200}") String baseUrl,
                    @Value("${zpy.internal-token:zpy-internal-dev-token}") String internalToken) {
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS))
                .build();
        this.vectorRestClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory(VECTOR_CONNECT_TIMEOUT_MS, VECTOR_READ_TIMEOUT_MS))
                .build();
        this.internalToken = internalToken == null ? "" : internalToken;
    }

    private static SimpleClientHttpRequestFactory requestFactory(int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        return factory;
    }

    /**
     * 调 AI 简历诊断（AI-PRS-02）：{@code POST /api/ai/resume/diagnose {resume: <文档>}}。
     *
     * @param resumeDocument 简历文档（JSON 对象）
     * @return AI 诊断结果 {@code {completenessScore, issues, suggestions, matchAdvice, summary}}
     * @throws BizException 41003：AI 服务不可用 / 超时 / 返回结构不合法
     */
    public Map<String, Object> diagnose(Map<String, Object> resumeDocument) {
        try {
            Map<String, Object> body = restClient.post()
                    .uri("/api/ai/resume/diagnose")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("resume", resumeDocument))
                    .retrieve()
                    .body(MAP_TYPE);
            if (body == null || !(body.get("completenessScore") instanceof Number)) {
                log.warn("AI 简历诊断返回结构不合法（缺少 completenessScore）");
                throw new BizException(ResumeErrorCode.AI_DIAGNOSE_FAILED);
            }
            return body;
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("调用 AI 简历诊断失败: {}", ex.toString());
            throw new BizException(ResumeErrorCode.AI_DIAGNOSE_FAILED);
        }
    }

    /**
     * 调 AI 附件解析（AI-PRS-01）：{@code POST /api/ai/resume/parse} multipart 字段名 {@code file}。
     *
     * @param data     文件字节
     * @param filename 转发给 AI 的文件名（ASCII，需带正确扩展名，AI 依据扩展名选择抽取器）
     * @param traceId  链路追踪 ID（可选表单字段）
     * @return AI 解析结果中的 {@code parsed} 对象
     * @throws BizException 41004：AI 服务不可用 / 超时 / 返回结构不合法（含 422 非简历 / 旧版 doc）
     */
    public Map<String, Object> parseResume(byte[] data, String filename, String traceId) {
        try {
            HttpHeaders fileHeaders = new HttpHeaders();
            fileHeaders.setContentType(MediaType.APPLICATION_OCTET_STREAM);
            ByteArrayResource resource = new ByteArrayResource(data) {
                @Override
                public String getFilename() {
                    return filename;
                }
            };
            MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
            parts.add("file", new HttpEntity<>(resource, fileHeaders));
            if (traceId != null && !traceId.isBlank()) {
                parts.add("traceId", traceId);
            }
            Map<String, Object> body = restClient.post()
                    .uri("/api/ai/resume/parse")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(parts)
                    .retrieve()
                    .body(MAP_TYPE);
            Object parsed = body == null ? null : body.get("parsed");
            if (!(parsed instanceof Map<?, ?> parsedMap)) {
                log.warn("AI 简历解析返回结构不合法（缺少 parsed）");
                throw new BizException(ResumeErrorCode.RESUME_PARSE_FAILED);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            parsedMap.forEach((key, value) -> result.put(String.valueOf(key), value));
            return result;
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("调用 AI 简历解析失败: {}", ex.toString());
            throw new BizException(ResumeErrorCode.RESUME_PARSE_FAILED);
        }
    }

    // ---- M8 契约 §6 / §11.2：简历向量同步与召回（全部 best-effort，异常吞掉记日志） ----

    /**
     * 简历向量写入（AI-MTC-01）：{@code POST /api/ai/matching/embed}
     * body {@code {items:[{id, type:"RESUME", text, city, category, visibility}]}}。
     *
     * <p>text = skills + expectedCategory + expectedCity + selfEvaluation +
     * experiences(title/company/description) + projects(name/description) +
     * educations(school/major/degree)，截断 1500 字符；去空白后为空则跳过不调用。
     * city / category 先经 {@link #sanitizeScalarField(String)} 清洗（移除引号 / 反斜杠 / 控制字符、
     * 截断 ≤100，清洗后为空则不发该字段），避免 AI schema 422 导致该简历永远不入向量。
     * 任何失败吞掉并记日志，不阻塞主流程。</p>
     *
     * @param doc 简历文档（id 为空时跳过）
     */
    public void embedResume(ResumeDocument doc) {
        if (doc == null || doc.getId() == null || doc.getId().isBlank()) {
            return;
        }
        String id = doc.getId();
        try {
            String text = buildResumeText(doc);
            if (text == null || text.isBlank()) {
                log.debug("简历向量文本为空，跳过写入 id={}", id);
                return;
            }
            Intent intent = doc.getIntent();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", id);
            item.put("type", "RESUME");
            item.put("text", text);
            if (intent != null) {
                String city = sanitizeScalarField(intent.getExpectedCity());
                if (city != null) {
                    item.put("city", city);
                }
                String category = sanitizeScalarField(intent.getExpectedCategory());
                if (category != null) {
                    item.put("category", category);
                }
            }
            item.put("visibility", ResumeVisibility.normalize(doc.getVisibility()));
            vectorRestClient.post()
                    .uri("/api/ai/matching/embed")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("items", List.of(item)))
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            log.warn("简历向量写入失败（忽略）id={}: {}", id, ex.toString());
        }
    }

    /**
     * 清洗向量标量字段（city / category）：双引号、反斜杠与控制字符（含换行 / 制表）替换为空格，
     * 合并连续空白并去首尾，截断至 ≤{@value #MAX_SCALAR_FIELD_LENGTH} 字符；
     * 清洗后为空返回 {@code null}（调用方不发送该字段）。
     */
    static String sanitizeScalarField(String value) {
        if (value == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(value.length());
        boolean pendingSpace = false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            boolean illegal = ch == '"' || ch == '\\' || Character.isISOControl(ch);
            char out = illegal ? ' ' : ch;
            if (out == ' ' || Character.isWhitespace(out)) {
                pendingSpace = sb.length() > 0;
                continue;
            }
            if (pendingSpace) {
                sb.append(' ');
                pendingSpace = false;
            }
            sb.append(out);
        }
        if (sb.length() == 0) {
            return null;
        }
        String cleaned = sb.toString();
        if (cleaned.length() > MAX_SCALAR_FIELD_LENGTH) {
            cleaned = cleaned.substring(0, MAX_SCALAR_FIELD_LENGTH);
            if (Character.isHighSurrogate(cleaned.charAt(cleaned.length() - 1))) {
                cleaned = cleaned.substring(0, cleaned.length() - 1);
            }
            cleaned = cleaned.trim();
        }
        return cleaned.isEmpty() ? null : cleaned;
    }

    /**
     * 简历向量删除：{@code POST /api/ai/matching/embed/remove} body {@code {type:"RESUME", ids:[id]}}。
     * 任何失败吞掉并记日志。
     *
     * @param id 简历 id（空白时跳过）
     */
    public void removeResume(String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        try {
            vectorRestClient.post()
                    .uri("/api/ai/matching/embed/remove")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("type", "RESUME", "ids", List.of(id)))
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            log.warn("简历向量删除失败（忽略）id={}: {}", id, ex.toString());
        }
    }

    /**
     * 推荐简历（AI-MTC-03）：{@code POST /api/ai/matching/recommend}
     * body {@code {sourceType:"JOB", queryId, queryText, targetType:"RESUME", topK}}。
     *
     * @param queryId   来源职位 id 字符串（可空）
     * @param queryText 职位文本（可空）
     * @param topK      返回条数
     * @return 按 AI 返回顺序的简历 id 列表；任何失败（连接 / 超时 / 非 2xx / 结构不合法）返回空列表
     */
    public List<String> recommendResumes(String queryId, String queryText, int topK) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("sourceType", "JOB");
            if (queryId != null) {
                payload.put("queryId", queryId);
            }
            if (queryText != null) {
                payload.put("queryText", queryText);
            }
            payload.put("targetType", "RESUME");
            payload.put("topK", topK);
            Map<String, Object> body = vectorRestClient.post()
                    .uri("/api/ai/matching/recommend")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(MAP_TYPE);
            Object rawItems = body == null ? null : body.get("items");
            if (!(rawItems instanceof List<?> items)) {
                log.warn("AI 简历向量推荐返回结构不合法（缺少 items）");
                return List.of();
            }
            List<String> ids = new ArrayList<>();
            for (Object raw : items) {
                if (!(raw instanceof Map<?, ?> item)) {
                    continue;
                }
                Object rawId = item.get("id");
                if (rawId == null) {
                    continue;
                }
                String id = String.valueOf(rawId);
                if (!id.isBlank()) {
                    ids.add(id);
                }
            }
            return List.copyOf(ids);
        } catch (Exception ex) {
            log.warn("调用 AI 简历向量推荐失败（忽略）: {}", ex.toString());
            return List.of();
        }
    }

    /**
     * 组装简历向量文本：skills + expectedCategory + expectedCity + selfEvaluation +
     * experiences(title/company/description) + projects(name/description) +
     * educations(school/major/degree)，截断 {@value #MAX_EMBED_TEXT_LENGTH} 字符。
     */
    static String buildResumeText(ResumeDocument doc) {
        StringBuilder sb = new StringBuilder();
        if (doc.getSkills() != null) {
            List<String> skills = new ArrayList<>();
            for (String skill : doc.getSkills()) {
                if (skill != null && !skill.isBlank()) {
                    skills.add(skill.trim());
                }
            }
            appendPart(sb, String.join(" ", skills));
        }
        Intent intent = doc.getIntent();
        if (intent != null) {
            appendPart(sb, intent.getExpectedCategory());
            appendPart(sb, intent.getExpectedCity());
        }
        appendPart(sb, doc.getSelfEvaluation());
        if (doc.getExperiences() != null) {
            for (Experience experience : doc.getExperiences()) {
                if (experience == null) {
                    continue;
                }
                appendPart(sb, joinNonBlank(experience.getTitle(), experience.getCompany()));
                appendPart(sb, experience.getDescription());
            }
        }
        if (doc.getProjects() != null) {
            for (Project project : doc.getProjects()) {
                if (project == null) {
                    continue;
                }
                appendPart(sb, project.getName());
                appendPart(sb, project.getDescription());
            }
        }
        if (doc.getEducations() != null) {
            for (Education education : doc.getEducations()) {
                if (education == null) {
                    continue;
                }
                appendPart(sb, joinNonBlank(education.getSchool(), education.getMajor(), education.getDegree()));
            }
        }
        String text = sb.toString().trim();
        return truncate(text, MAX_EMBED_TEXT_LENGTH);
    }

    private static void appendPart(StringBuilder sb, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append(value.trim());
    }

    private static String joinNonBlank(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part != null && !part.isBlank()) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(part.trim());
            }
        }
        return sb.toString();
    }

    private static String truncate(String text, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }
        int end = maxLength;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }
}
