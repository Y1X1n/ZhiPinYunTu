package com.zhipinyuntu.resume.client;

import com.zhipinyuntu.common.error.BizException;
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

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 服务客户端（M1_CONTRACTS §5 / §8：简历诊断 AI-PRS-02、附件解析 AI-PRS-01）。
 *
 * <p>连接超时 5s、读取超时 100s（AI 服务内部对 DeepSeek 有 60s 读超时 + 最多 1 次重试）。
 * 任何失败（连接 / 超时 / 非 2xx / 返回结构不合法）统一映射为：诊断 → 41003，解析 → 41004。
 * 日志只记录状态与异常摘要，不记录简历正文。</p>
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

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final RestClient restClient;

    public AiClient(@Value("${zpy.ai-service-url:http://127.0.0.1:8200}") String baseUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        factory.setReadTimeout(READ_TIMEOUT_MS);
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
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
}
