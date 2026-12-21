package com.zhipinyuntu.hub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhipinyuntu.common.trace.TraceContext;
import com.zhipinyuntu.hub.client.AiInterviewClient;
import com.zhipinyuntu.hub.client.ApplicationClient;
import com.zhipinyuntu.hub.client.UpstreamException;
import com.zhipinyuntu.hub.repository.HubTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 面试邀约确认事件处理（M2_CONTRACTS §2，task_type=INTERVIEW_QUESTIONS）：
 *
 * <ol>
 *   <li>解析信封 {@code {eventId, payload:{inviteId, applicationId, job, resume, focus}}}；幂等插入
 *       {@code hub_tasks(task_type='INTERVIEW_QUESTIONS', biz_id=inviteId, event_id=eventId, status='RUNNING',
 *       input=payloadJson)} ON CONFLICT (event_id) DO NOTHING，已存在（重复消费）直接返回；</li>
 *   <li>调 AI {@code POST /api/ai/interview/questions}（body {@code {job, resume, focus}}；超时 90s；
 *       失败重试 2 次，间隔 1s / 2s）；</li>
 *   <li>成功：调 application-service 内部 {@code PUT /api/application/internal/interview-invites/{inviteId}/questions
 *       {questions}}，更新 hub_task {@code status=DONE, output={questionCount}}；</li>
 *   <li>终失败：更新 hub_task {@code status=FAILED, error_msg}，记日志（不抛异常、不重投）。</li>
 * </ol>
 *
 * @author zhipinyuntu
 */
@Service
public class InterviewQuestionsProcessor {

    private static final Logger log = LoggerFactory.getLogger(InterviewQuestionsProcessor.class);

    /** 任务类型（hub_tasks.task_type）。 */
    public static final String TASK_TYPE = HubTaskRepository.TASK_TYPE_INTERVIEW_QUESTIONS;
    /** AI 出题最大尝试次数：首次 + 重试 2 次。 */
    public static final int MAX_ATTEMPTS = 3;
    /** 重试间隔（毫秒）：第 1 次失败后 1s，第 2 次失败后 2s。 */
    static final long[] RETRY_DELAYS_MS = {1000L, 2000L};

    private final HubTaskRepository hubTaskRepository;
    private final ApplicationClient applicationClient;
    private final AiInterviewClient aiInterviewClient;
    private final ObjectMapper objectMapper;
    private final Sleeper sleeper;
    private final AiQuotaGate aiQuotaGate;

    public InterviewQuestionsProcessor(HubTaskRepository hubTaskRepository,
                                       ApplicationClient applicationClient,
                                       AiInterviewClient aiInterviewClient,
                                       ObjectMapper objectMapper,
                                       Sleeper sleeper,
                                       AiQuotaGate aiQuotaGate) {
        this.hubTaskRepository = hubTaskRepository;
        this.applicationClient = applicationClient;
        this.aiInterviewClient = aiInterviewClient;
        this.objectMapper = objectMapper;
        this.sleeper = sleeper;
        this.aiQuotaGate = aiQuotaGate;
    }

    /**
     * 处理一条 Kafka 消息（UTF-8 JSON 信封）。所有异常在方法内消化并记日志，不向外抛出。
     */
    public void handle(String message) {
        if (message == null || message.isBlank()) {
            log.warn("忽略空面试确认事件消息");
            return;
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(message);
        } catch (Exception ex) {
            log.warn("忽略无法解析的面试确认事件消息: {}", abbreviate(message, 200));
            return;
        }
        if (root == null || !root.isObject()) {
            log.warn("忽略非对象面试确认事件消息: {}", abbreviate(message, 200));
            return;
        }
        String eventId = text(root, "eventId");
        if (eventId == null) {
            log.warn("忽略缺少 eventId 的面试确认事件消息");
            return;
        }
        JsonNode payload = root.get("payload");
        if (payload == null || !payload.isObject()) {
            log.warn("忽略缺少 payload 的面试确认事件 eventId={}", eventId);
            return;
        }
        String inviteId = asIdText(payload.get("inviteId"));
        if (inviteId == null) {
            log.warn("忽略缺少 inviteId 的面试确认事件 eventId={}", eventId);
            return;
        }
        String eventType = text(root, "eventType");
        String traceId = sanitizeTraceId(text(root, "traceId"));
        TraceContext.put(traceId);
        try {
            log.info("收到面试确认事件 inviteId={} eventId={} eventType={} traceId={}",
                    inviteId, eventId, eventType, traceId);
            String payloadJson;
            try {
                payloadJson = objectMapper.writeValueAsString(payload);
            } catch (JsonProcessingException ex) {
                payloadJson = payload.toString();
            }
            Optional<Long> taskId = hubTaskRepository.insertIfAbsent(TASK_TYPE, inviteId, eventId, payloadJson,
                    traceId);
            if (taskId.isEmpty()) {
                log.info("面试确认事件重复（eventId 已处理），跳过 inviteId={} eventId={} traceId={}",
                        inviteId, eventId, traceId);
                return;
            }
            process(taskId.get(), inviteId, payload, eventId, traceId);
        } catch (Exception ex) {
            // 不向外抛异常：避免 Kafka 容器无限重投（终失败已记录 hub_task / 日志）
            log.error("处理面试确认事件异常（已忽略，不重投） inviteId={} eventId={} traceId={}",
                    inviteId, eventId, traceId, ex);
        } finally {
            TraceContext.clear();
        }
    }

    private void process(long taskId, String inviteId, JsonNode payload, String eventId, String traceId) {
        // 校验事件载荷并组装 AI 出题请求体（不合法不重试，直接终失败）
        ObjectNode body;
        try {
            body = buildQuestionsBody(payload);
        } catch (UpstreamException ex) {
            recordFailure(taskId, inviteId, eventId, ex.getMessage(), traceId);
            return;
        }
        // 调 AI 出题：超时 90s；失败重试 2 次（间隔 1s / 2s）
        JsonNode result = null;
        String lastError = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                result = questionsWithQuota(body, traceId);
                break;
            } catch (Exception ex) {
                lastError = errorMessage(ex);
                log.warn("AI 面试出题失败 inviteId={} eventId={} attempt={}/{} error={}",
                        inviteId, eventId, attempt, MAX_ATTEMPTS, lastError);
                incrementRetryQuietly(taskId);
                if (attempt < MAX_ATTEMPTS) {
                    try {
                        sleeper.sleep(RETRY_DELAYS_MS[attempt - 1]);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        lastError = "AI 面试出题被中断";
                        result = null;
                        break;
                    }
                }
            }
        }
        if (result == null) {
            recordFailure(taskId, inviteId, eventId,
                    lastError == null || lastError.isBlank() ? "面试出题失败" : lastError, traceId);
            return;
        }
        JsonNode questions = result.get("questions");
        // 回写 application-service 内部接口
        try {
            applicationClient.putInterviewQuestions(inviteId, questions, traceId);
        } catch (Exception ex) {
            log.error("回写面试题失败 inviteId={} eventId={} traceId={}: {}",
                    inviteId, eventId, traceId, ex.getMessage());
            recordFailure(taskId, inviteId, eventId, "回写面试题失败: " + ex.getMessage(), traceId);
            return;
        }
        int count = questions == null || !questions.isArray() ? 0 : questions.size();
        String outputJson;
        try {
            ObjectNode output = objectMapper.createObjectNode();
            output.put("questionCount", count);
            outputJson = objectMapper.writeValueAsString(output);
        } catch (JsonProcessingException ex) {
            outputJson = "{\"questionCount\":" + count + "}";
        }
        try {
            hubTaskRepository.markDone(taskId, outputJson);
            log.info("面试出题完成并回写 inviteId={} eventId={} questionCount={} traceId={}",
                    inviteId, eventId, count, traceId);
        } catch (Exception ex) {
            log.error("更新 hub_task DONE 失败 taskId={} inviteId={} eventId={}", taskId, inviteId, eventId, ex);
        }
    }

    /**
     * 以高优先级（面试类）获取 AI 并发配额后调用出题；获取超时视为本次 AI 失败走既有重试路径。
     */
    private JsonNode questionsWithQuota(JsonNode body, String traceId) {
        if (!aiQuotaGate.acquire(true, aiQuotaGate.acquireTimeoutMs())) {
            throw new UpstreamException("等待 AI 配额超时");
        }
        try {
            return aiInterviewClient.questions(body, traceId);
        } finally {
            aiQuotaGate.release(true);
        }
    }

    /**
     * 组装 AI 出题请求体：{@code {job:{title, description?, profile?, city?, category?, experience?, education?},
     * resume, focus?}}；校验 job.title 与 resume。
     */
    private ObjectNode buildQuestionsBody(JsonNode payload) {
        JsonNode job = payload.get("job");
        if (job == null || !job.isObject()) {
            throw new UpstreamException("事件缺少 job 字段");
        }
        String title = text(job, "title");
        if (title == null) {
            throw new UpstreamException("事件缺少 job.title");
        }
        JsonNode resume = payload.get("resume");
        if (resume == null || !resume.isObject()) {
            throw new UpstreamException("事件缺少 resume 简历快照");
        }
        ObjectNode body = objectMapper.createObjectNode();
        ObjectNode jobNode = body.putObject("job");
        jobNode.put("title", title.trim());
        copyText(job, "description", jobNode);
        copyText(job, "city", jobNode);
        copyText(job, "category", jobNode);
        copyText(job, "experience", jobNode);
        copyText(job, "education", jobNode);
        copyObject(job, "profile", jobNode);
        body.set("resume", resume);
        String focus = text(payload, "focus");
        if (focus != null) {
            body.put("focus", focus);
        }
        return body;
    }

    /**
     * 终失败：更新 hub_task FAILED 并记日志（不重投）。
     */
    private void recordFailure(long taskId, String inviteId, String eventId, String error, String traceId) {
        String safeError = error == null || error.isBlank() ? "面试出题失败" : error;
        try {
            hubTaskRepository.markFailed(taskId, truncate(safeError, 2000));
        } catch (Exception ex) {
            log.error("更新 hub_task FAILED 失败 taskId={} inviteId={} eventId={}", taskId, inviteId, eventId, ex);
        }
        log.error("面试出题终失败 inviteId={} eventId={} traceId={} error={}", inviteId, eventId, traceId, safeError);
    }

    private void incrementRetryQuietly(long taskId) {
        try {
            hubTaskRepository.incrementRetry(taskId);
        } catch (Exception ex) {
            log.warn("更新 hub_task retry_count 失败 taskId={}: {}", taskId, ex.getMessage());
        }
    }

    private static void copyText(JsonNode source, String field, ObjectNode target) {
        JsonNode value = source.get(field);
        if (value == null || value.isNull()) {
            return;
        }
        String text = value.asText();
        if (text != null && !text.isBlank()) {
            target.put(field, text);
        }
    }

    private static void copyObject(JsonNode source, String field, ObjectNode target) {
        JsonNode value = source.get(field);
        if (value != null && value.isObject()) {
            target.set(field, value);
        }
    }

    private static String errorMessage(Exception ex) {
        return ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
    }

    private static String asIdText(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText();
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String sanitizeTraceId(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return TraceContext.newTraceId();
        }
        String trimmed = traceId.trim();
        if (trimmed.length() > 64) {
            trimmed = trimmed.substring(0, 64);
        }
        StringBuilder safe = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                safe.append(c);
            }
        }
        return safe.length() == 0 ? TraceContext.newTraceId() : safe.toString();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? null : text;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String abbreviate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "...";
    }
}
