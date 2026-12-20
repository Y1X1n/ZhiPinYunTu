package com.zhipinyuntu.application.client;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.trace.TraceContext;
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
import java.util.List;
import java.util.Map;

/**
 * AI 面试能力客户端（M2_CONTRACTS §1.3 / §3）：
 *
 * <ul>
 *   <li>{@code POST /api/ai/interview/followup}（AI-INT-02，追问决策；超时 30s，失败由调用方降级为 NEXT）；</li>
 *   <li>{@code POST /api/ai/voice/asr}（AI-VOC-01，multipart {@code file}；非 2xx / 超时 / 未配置统一映射 50002）。</li>
 * </ul>
 *
 * <p>响应体即 AI 数据本身（无 {@code Result} 信封）。日志只记录状态与异常摘要，不记录作答 / 转写正文。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class AiInterviewClient {

    private static final Logger log = LoggerFactory.getLogger(AiInterviewClient.class);

    /** 连接超时（毫秒）。 */
    static final int CONNECT_TIMEOUT_MS = 5_000;
    /** 追问决策读取超时（毫秒）：M2_CONTRACTS §1.3 规定 30s。 */
    static final int FOLLOWUP_READ_TIMEOUT_MS = 30_000;
    /** ASR 读取超时（毫秒）：AI 服务内部对上游 ASR 读超时 60s，此处放宽到 70s。 */
    static final int ASR_READ_TIMEOUT_MS = 70_000;

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final RestClient followupClient;
    private final RestClient asrClient;

    public AiInterviewClient(@Value("${zpy.ai-service-url:http://127.0.0.1:8200}") String baseUrl) {
        this.followupClient = buildClient(baseUrl, FOLLOWUP_READ_TIMEOUT_MS);
        this.asrClient = buildClient(baseUrl, ASR_READ_TIMEOUT_MS);
    }

    private static RestClient buildClient(String baseUrl, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        factory.setReadTimeout(readTimeoutMs);
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    /**
     * 追问决策（AI-INT-02）：{@code {action:"FOLLOW_UP"|"NEXT", followupQuestion?, reason?}}。
     *
     * @throws AiCallException 调用失败 / 超时 / 非 2xx / 返回结构不合法（由调用方降级为 NEXT）
     */
    public FollowupDecision followup(String question, String answer, String jobTitle,
                                     List<Map<String, String>> history) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("question", question);
            body.put("answer", answer);
            if (jobTitle != null && !jobTitle.isBlank()) {
                body.put("jobTitle", jobTitle);
            }
            if (history != null && !history.isEmpty()) {
                body.put("history", history);
            }
            Map<String, Object> resp = followupClient.post()
                    .uri("/api/ai/interview/followup")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(MAP_TYPE);
            if (resp == null) {
                throw new AiCallException("AI 追问决策返回为空");
            }
            Object action = resp.get("action");
            if (!(action instanceof String actionText)
                    || !("FOLLOW_UP".equals(actionText) || "NEXT".equals(actionText))) {
                throw new AiCallException("AI 追问决策返回结构不合法（action）");
            }
            Object followupQuestion = resp.get("followupQuestion");
            String followupText = followupQuestion instanceof String s && !s.isBlank() ? s.trim() : null;
            if ("FOLLOW_UP".equals(actionText) && followupText == null) {
                throw new AiCallException("AI 追问决策返回结构不合法（缺少 followupQuestion）");
            }
            return new FollowupDecision(actionText, followupText);
        } catch (AiCallException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("调用 AI 追问决策失败（将降级为 NEXT）: {}", ex.toString());
            throw new AiCallException("AI 追问决策调用失败: " + ex.getClass().getSimpleName(), ex);
        }
    }

    /**
     * 语音转写（AI-VOC-01）：multipart 字段 {@code file} → 返回转写文本。
     *
     * @throws BizException 50002 ASR_FAILED：AI 非 2xx（含 503 未配置）/ 超时 / 连接失败 / 返回结构不合法
     */
    public String transcribe(byte[] data, String filename, String contentType) {
        try {
            HttpHeaders fileHeaders = new HttpHeaders();
            fileHeaders.setContentType(MediaType.parseMediaType(contentType));
            ByteArrayResource resource = new ByteArrayResource(data) {
                @Override
                public String getFilename() {
                    return filename;
                }
            };
            MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
            parts.add("file", new HttpEntity<>(resource, fileHeaders));
            String traceId = TraceContext.current();
            if (traceId != null && !traceId.isBlank()) {
                parts.add("traceId", traceId);
            }
            Map<String, Object> resp = asrClient.post()
                    .uri("/api/ai/voice/asr")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(parts)
                    .retrieve()
                    .body(MAP_TYPE);
            Object text = resp == null ? null : resp.get("text");
            if (!(text instanceof String textValue)) {
                log.warn("AI 语音转写返回结构不合法（缺少 text）");
                throw new BizException(CommonErrorCode.ASR_FAILED);
            }
            return textValue;
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("调用 AI 语音转写失败（降级文字作答）: {}", ex.toString());
            throw new BizException(CommonErrorCode.ASR_FAILED);
        }
    }

    /**
     * 追问决策结果。
     *
     * @param action           FOLLOW_UP / NEXT
     * @param followupQuestion 追问文本（FOLLOW_UP 时非空）
     */
    public record FollowupDecision(String action, String followupQuestion) {
    }

    /**
     * AI 面试能力调用失败（追问决策降级 / 语音转写映射 50002 的中间异常）。
     */
    public static class AiCallException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        public AiCallException(String message) {
            super(message);
        }

        public AiCallException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
