package com.zhipinyuntu.talent.coach.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import com.zhipinyuntu.common.trace.TraceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * COACH 外部 HTTP 客户端：AI 单轮应答、知识向量检索、ASR、TTS、简历解析，以及 user 风控敏感词库（降级容错）。
 *
 * <p>直连服务端口（不经网关），统一带 X-Internal-Token；非 2xx / 超时 / 结构非法抛 {@link AiUpstreamException}，
 * 由调用方按业务语义映射为 44005 / 50002 / 50004 / 41004 或知识库降级。日志不打印 Token 与对话正文。</p>
 */
@Component
public class CoachAiClient {

    private static final Logger log = LoggerFactory.getLogger(CoachAiClient.class);

    public static final int TURN_READ_TIMEOUT_MS = 45_000;

    private final ObjectMapper objectMapper;
    private final String internalToken;
    private final RestClient aiTurnClient;
    private final RestClient aiKbClient;
    private final RestClient aiVoiceClient;
    private final RestClient aiResumeClient;
    private final RestClient userClient;

    public CoachAiClient(ObjectMapper objectMapper,
                         @Value("${zpy.ai-service-url:http://127.0.0.1:8200}") String aiBaseUrl,
                         @Value("${zpy.internal-token:zpy-internal-dev-token}") String internalToken,
                         @Value("${zpy.user-service-url:http://127.0.0.1:8101}") String userServiceUrl) {
        this.objectMapper = objectMapper;
        this.internalToken = internalToken == null ? "" : internalToken;
        this.aiTurnClient = buildClient(aiBaseUrl, 5_000, TURN_READ_TIMEOUT_MS);
        this.aiKbClient = buildClient(aiBaseUrl, 2_000, 6_000);
        this.aiVoiceClient = buildClient(aiBaseUrl, 5_000, 60_000);
        this.aiResumeClient = buildClient(aiBaseUrl, 5_000, 100_000);
        this.userClient = buildClient(userServiceUrl, 1_000, 3_000);
    }

    private static RestClient buildClient(String baseUrl, int connectMs, int readMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectMs);
        factory.setReadTimeout(readMs);
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    /** 调 AI POST /api/ai/coach/turn（read timeout 45s），失败抛 AiUpstreamException。 */
    public JsonNode coachTurn(Map<String, Object> payload) {
        return postJson(aiTurnClient, "/api/ai/coach/turn", payload, "coach/turn");
    }

    /** 调 AI POST /api/ai/talent-kb/search，失败抛 AiUpstreamException（由调用方降级 PG）。 */
    public JsonNode kbSearch(Map<String, Object> payload) {
        return postJson(aiKbClient, "/api/ai/talent-kb/search", payload, "talent-kb/search");
    }

    /** 调 AI POST /api/ai/voice/asr（multipart 字段 file + traceId），失败抛 AiUpstreamException。 */
    public AsrResult asr(byte[] wavBytes, String filename) {
        try {
            HttpHeaders fileHeaders = new HttpHeaders();
            fileHeaders.setContentType(MediaType.parseMediaType("audio/wav"));
            ByteArrayResource resource = new ByteArrayResource(wavBytes) {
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
            String raw = aiVoiceClient.post()
                    .uri("/api/ai/voice/asr")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(parts)
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(raw == null ? "{}" : raw);
            JsonNode textNode = root.get("text");
            if (textNode == null || !textNode.isTextual()) {
                throw new AiUpstreamException("AI ASR 响应缺少 text 字段");
            }
            Long durationMs = root.hasNonNull("durationMs") && root.get("durationMs").isNumber()
                    ? root.get("durationMs").longValue() : null;
            return new AsrResult(textNode.asText(), durationMs);
        } catch (AiUpstreamException ex) {
            throw ex;
        } catch (HttpStatusCodeException ex) {
            log.warn("AI ASR 返回非成功状态 status={}", ex.getStatusCode().value());
            throw new AiUpstreamException("AI ASR HTTP " + ex.getStatusCode().value());
        } catch (Exception ex) {
            log.warn("调用 AI ASR 异常 type={}", ex.getClass().getSimpleName());
            throw new AiUpstreamException("AI ASR 调用失败", ex);
        }
    }

    /** 调 AI POST /api/ai/voice/tts（JSON text/voiceId/format=wav），返回 WAV 字节，失败抛 AiUpstreamException。 */
    public byte[] tts(String text, String voiceId) {
        try {
            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("text", text);
            body.put("voiceId", (voiceId == null || voiceId.isBlank()) ? "stella" : voiceId);
            body.put("format", "wav");
            body.put("traceId", TraceContext.current());
            byte[] data = aiVoiceClient.post()
                    .uri("/api/ai/voice/tts")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(byte[].class);
            if (data == null || data.length < 12 || data[0] != 'R' || data[1] != 'I' || data[2] != 'F' || data[3] != 'F') {
                throw new AiUpstreamException("AI TTS 返回非有效 WAV 音频");
            }
            return data;
        } catch (AiUpstreamException ex) {
            throw ex;
        } catch (HttpStatusCodeException ex) {
            log.warn("AI TTS 返回非成功状态 status={}", ex.getStatusCode().value());
            throw new AiUpstreamException("AI TTS HTTP " + ex.getStatusCode().value());
        } catch (Exception ex) {
            log.warn("调用 AI TTS 异常 type={}", ex.getClass().getSimpleName());
            throw new AiUpstreamException("AI TTS 调用失败", ex);
        }
    }

    /** 调 AI POST /api/ai/resume/parse（multipart file），返回 parsed 节点。 */
    public JsonNode parseResume(byte[] bytes, String filename) {
        try {
            HttpHeaders fileHeaders = new HttpHeaders();
            fileHeaders.setContentType(MediaType.APPLICATION_OCTET_STREAM);
            ByteArrayResource resource = new ByteArrayResource(bytes) {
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
            String raw = aiResumeClient.post()
                    .uri("/api/ai/resume/parse")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(parts)
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(raw == null ? "{}" : raw);
            if (root != null && root.has("parsed") && root.get("parsed").isObject()) {
                return root.get("parsed");
            }
            if (root != null && root.isObject() && (root.has("educations") || root.has("experiences"))) {
                return root;
            }
            throw new AiUpstreamException("AI 简历解析返回缺少 parsed 对象");
        } catch (AiUpstreamException ex) {
            throw ex;
        } catch (HttpStatusCodeException ex) {
            log.warn("AI 简历解析返回非成功状态 status={}", ex.getStatusCode().value());
            throw new AiUpstreamException("AI 简历解析 HTTP " + ex.getStatusCode().value(), ex);
        } catch (Exception ex) {
            log.warn("调用 AI 简历解析异常 type={}", ex.getClass().getSimpleName());
            throw new AiUpstreamException("AI 简历解析调用失败", ex);
        }
    }

    /**
     * 拉取 user-service 启用敏感词（GET /api/user/internal/risk/sensitive-words）。
     * 返回 null 表示调用失败（调用方降级本地禁问词表），非 null 为远端词列表（可能为空）。
     */
    public List<String> fetchUserSensitiveWords() {
        try {
            String raw = userClient.get()
                    .uri("/api/user/internal/risk/sensitive-words")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(raw == null ? "{}" : raw);
            if (!root.path("code").isInt() || root.path("code").asInt() != 0) {
                return null;
            }
            JsonNode data = root.get("data");
            if (data == null || !data.isObject()) {
                return null;
            }
            if (data.has("sensitiveEnabled") && !data.get("sensitiveEnabled").asBoolean(true)) {
                return List.of();
            }
            JsonNode words = data.get("words");
            List<String> list = new ArrayList<>();
            if (words != null && words.isArray()) {
                for (JsonNode w : words) {
                    String word = w.path("word").asText("").trim();
                    if (!word.isEmpty()) {
                        list.add(word);
                    }
                }
            }
            return list;
        } catch (Exception ex) {
            log.warn("拉取 user 敏感词库失败，降级本地禁问词表 type={}", ex.getClass().getSimpleName());
            return null;
        }
    }

    private JsonNode postJson(RestClient client, String path, Map<String, Object> payload, String label) {
        try {
            String raw = client.post()
                    .uri(path)
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(String.class);
            JsonNode node = objectMapper.readTree(raw == null ? "{}" : raw);
            if (node == null || !node.isObject()) {
                throw new AiUpstreamException(label + " 返回非 JSON 对象");
            }
            return node;
        } catch (AiUpstreamException ex) {
            throw ex;
        } catch (HttpStatusCodeException ex) {
            log.warn("调用 AI {} 返回非成功状态 status={}", label, ex.getStatusCode().value());
            throw new AiUpstreamException("AI " + label + " HTTP " + ex.getStatusCode().value());
        } catch (Exception ex) {
            log.warn("调用 AI {} 异常 type={}", label, ex.getClass().getSimpleName());
            throw new AiUpstreamException("AI " + label + " 调用失败", ex);
        }
    }

    public record AsrResult(String text, Long durationMs) {
    }

    public static class AiUpstreamException extends RuntimeException {
        public AiUpstreamException(String message) {
            super(message);
        }

        public AiUpstreamException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
