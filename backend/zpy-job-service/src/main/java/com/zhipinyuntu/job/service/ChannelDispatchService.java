package com.zhipinyuntu.job.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.job.domain.Channel;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.repository.ChannelRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 渠道分发（CHN-01 / CHN-02，M8_CONTRACTS §5.2）：职位进入 / 离开 PUBLISHED 时 best-effort 异步推送到全部启用渠道。
 *
 * <ul>
 *   <li>PUBLISH / OFFLINE：异步（小线程池，守护线程）向每个启用渠道推送，不阻塞主流程；</li>
 *   <li>PING：管理端「测试推送」同步调用，固定 {@code {"event":"PING","occurredAt":ISO,"job":null}}；</li>
 *   <li>请求头：{@code X-Zpy-Event}、{@code X-Zpy-Delivery}（UUID）、{@code X-Zpy-Signature: sha256=<hex>}，
 *       其中 hex = HMAC-SHA256(secret, rawBody)；</li>
 *   <li>超时 connect 2s / read 5s；每次请求前经 {@link WebhookUrlGuard} 再次校验目标地址（防 DNS rebinding），
 *       被拒时记一条 FAILED delivery 且不抛异常；2xx → SUCCESS，否则 / 异常 → FAILED（error 截断 300）；
 *       每次写一条 dist_deliveries。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class ChannelDispatchService {

    private static final Logger log = LoggerFactory.getLogger(ChannelDispatchService.class);

    /** 分发事件请求头。 */
    public static final String HEADER_EVENT = "X-Zpy-Event";
    /** 分发唯一标识请求头（UUID）。 */
    public static final String HEADER_DELIVERY = "X-Zpy-Delivery";
    /** 签名请求头（{@code sha256=<hex>}）。 */
    public static final String HEADER_SIGNATURE = "X-Zpy-Signature";

    public static final String EVENT_PUBLISH = "PUBLISH";
    public static final String EVENT_OFFLINE = "OFFLINE";
    public static final String EVENT_PING = "PING";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";

    /** 签名前缀（与 X-Zpy-Signature 头一致）。 */
    public static final String SIGNATURE_PREFIX = "sha256=";
    /** error 字段最大长度（DB VARCHAR(300)）。 */
    static final int MAX_ERROR_LENGTH = 300;

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private final ChannelRepository channelRepository;
    private final ObjectMapper objectMapper;
    private final RestClient webhookRestClient;
    private final WebhookUrlGuard webhookUrlGuard;
    private final Executor executor;

    @Autowired
    public ChannelDispatchService(ChannelRepository channelRepository, ObjectMapper objectMapper,
                                  @Qualifier("channelWebhookRestClient") RestClient webhookRestClient,
                                  WebhookUrlGuard webhookUrlGuard) {
        this(channelRepository, objectMapper, webhookRestClient, webhookUrlGuard, newDaemonPool());
    }

    /**
     * 测试可见构造器：可注入自定义 Executor 与 URL 守卫。
     */
    ChannelDispatchService(ChannelRepository channelRepository, ObjectMapper objectMapper,
                           RestClient webhookRestClient, WebhookUrlGuard webhookUrlGuard, Executor executor) {
        this.channelRepository = channelRepository;
        this.objectMapper = objectMapper;
        this.webhookRestClient = webhookRestClient;
        this.webhookUrlGuard = webhookUrlGuard;
        this.executor = executor;
    }

    /** 异步分发线程池：2 个守护线程 + 有界队列（500），队列满时丢弃并记 warn，避免无界堆积。 */
    private static final int DISPATCH_POOL_SIZE = 2;
    private static final int DISPATCH_QUEUE_CAPACITY = 500;
    private static final long DISPATCH_KEEP_ALIVE_SECONDS = 60L;

    private static ExecutorService newDaemonPool() {
        AtomicInteger threadIndex = new AtomicInteger(1);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                DISPATCH_POOL_SIZE, DISPATCH_POOL_SIZE, DISPATCH_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(DISPATCH_QUEUE_CAPACITY),
                runnable -> {
                    Thread thread = new Thread(runnable, "channel-dispatch-" + threadIndex.getAndIncrement());
                    thread.setDaemon(true);
                    return thread;
                },
                (runnable, pool) -> log.warn("渠道分发队列已满（容量 {}），丢弃本次分发", DISPATCH_QUEUE_CAPACITY));
        return executor;
    }

    @PreDestroy
    void shutdown() {
        if (executor instanceof ExecutorService service) {
            service.shutdown();
        }
    }

    // ------------------------------------------------------------------ 对外入口

    /**
     * 异步推送 PUBLISH（职位审核通过 / 恢复招聘后调用）。
     */
    public void dispatchPublish(Job job) {
        if (job == null) {
            return;
        }
        submit(() -> dispatchToEnabledChannels(job, EVENT_PUBLISH));
    }

    /**
     * 异步推送 OFFLINE（HR 下线 / 暂停 / 平台下架 / 到期过期后调用）。
     */
    public void dispatchOffline(Job job) {
        if (job == null) {
            return;
        }
        submit(() -> dispatchToEnabledChannels(job, EVENT_OFFLINE));
    }

    /**
     * 同步测试推送 PING：写一条 job_id=0 / event=PING 的分发记录并返回结果。
     */
    public DeliveryOutcome testPush(Channel channel) {
        return deliver(channel, 0L, EVENT_PING, buildPingPayload());
    }

    // ------------------------------------------------------------------ 分发实现

    private void submit(Runnable task) {
        try {
            executor.execute(() -> {
                try {
                    task.run();
                } catch (Exception ex) {
                    log.warn("渠道分发任务异常: {}", ex.getClass().getSimpleName());
                }
            });
        } catch (Exception ex) {
            log.warn("提交渠道分发任务失败: {}", ex.getClass().getSimpleName());
        }
    }

    private void dispatchToEnabledChannels(Job job, String event) {
        List<Channel> channels;
        try {
            channels = channelRepository.listEnabled();
        } catch (Exception ex) {
            log.warn("查询启用分发渠道失败 event={}: {}", event, ex.getClass().getSimpleName());
            return;
        }
        if (channels == null || channels.isEmpty()) {
            return;
        }
        String payload;
        try {
            payload = buildJobPayload(job, event);
        } catch (Exception ex) {
            log.warn("构造渠道分发载荷失败 jobId={} event={}: {}", job.id(), event, ex.getClass().getSimpleName());
            return;
        }
        for (Channel channel : channels) {
            try {
                deliver(channel, job.id(), event, payload);
            } catch (Exception ex) {
                log.warn("渠道分发异常 channelId={} jobId={} event={}: {}",
                        channel.id(), job.id(), event, ex.getClass().getSimpleName());
            }
        }
    }

    /**
     * 向单个渠道发送一次请求并写分发记录（任何异常都不向外抛出；目标地址被 URL 守卫拒绝时记 FAILED）。
     */
    DeliveryOutcome deliver(Channel channel, long jobId, String event, String body) {
        DeliveryOutcome outcome;
        String rejected = validateTarget(channel);
        if (rejected != null) {
            outcome = new DeliveryOutcome(STATUS_FAILED, null, truncate(rejected, MAX_ERROR_LENGTH));
        } else {
            byte[] rawBody = body.getBytes(StandardCharsets.UTF_8);
            String deliveryId = UUID.randomUUID().toString();
            String signature = signatureHeader(channel.secret(), rawBody);
            try {
                RawResponse response = webhookRestClient.post()
                        .uri(channel.webhookUrl())
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HEADER_EVENT, event)
                        .header(HEADER_DELIVERY, deliveryId)
                        .header(HEADER_SIGNATURE, signature)
                        .body(rawBody)
                        .exchange((request, res) -> {
                            int code = res.getStatusCode().value();
                            String text = "";
                            try {
                                text = new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
                            } catch (Exception ignored) {
                                // 读取响应体失败不影响状态判定
                            }
                            return new RawResponse(code, text);
                        });
                int status = response == null ? 0 : response.status();
                if (status >= 200 && status < 300) {
                    outcome = new DeliveryOutcome(STATUS_SUCCESS, status, null);
                } else {
                    String detail = "HTTP " + status
                            + (response != null && response.body() != null && !response.body().isBlank()
                            ? ": " + response.body() : "");
                    outcome = new DeliveryOutcome(STATUS_FAILED, status, truncate(detail, MAX_ERROR_LENGTH));
                }
            } catch (Exception ex) {
                outcome = new DeliveryOutcome(STATUS_FAILED, null, truncate(ex.toString(), MAX_ERROR_LENGTH));
            }
        }
        try {
            channelRepository.insertDelivery(channel.id(), jobId, event, outcome.status(),
                    outcome.httpStatus(), outcome.error());
        } catch (Exception ex) {
            log.warn("记录渠道分发结果失败 channelId={} jobId={} event={}: {}",
                    channel.id(), jobId, event, ex.getClass().getSimpleName());
        }
        return outcome;
    }

    /**
     * 推送前再次校验目标地址（防 DNS rebinding）；被拒返回原因，通过返回 null。
     */
    private String validateTarget(Channel channel) {
        try {
            webhookUrlGuard.validate(channel.webhookUrl());
            return null;
        } catch (Exception ex) {
            String message = ex.getMessage();
            return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
        }
    }

    // ------------------------------------------------------------------ 载荷构造

    String buildJobPayload(Job job, String event) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", event);
        payload.put("occurredAt", ISO.format(OffsetDateTime.now()));
        Map<String, Object> jobNode = new LinkedHashMap<>();
        jobNode.put("id", job.id());
        jobNode.put("title", job.title());
        jobNode.put("category", job.category());
        jobNode.put("city", job.city());
        jobNode.put("workType", job.workType());
        jobNode.put("salaryMin", job.salaryMin());
        jobNode.put("salaryMax", job.salaryMax());
        jobNode.put("salaryNegotiable", job.salaryNegotiable());
        jobNode.put("experience", job.experience());
        jobNode.put("education", job.education());
        jobNode.put("headcount", job.headcount());
        jobNode.put("description", job.description());
        jobNode.put("companyId", job.companyId());
        jobNode.put("companyName", job.companyName());
        payload.put("job", jobNode);
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            throw new IllegalStateException("序列化渠道分发载荷失败", ex);
        }
    }

    String buildPingPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", EVENT_PING);
        payload.put("occurredAt", ISO.format(OffsetDateTime.now()));
        payload.put("job", null);
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            throw new IllegalStateException("序列化渠道测试推送载荷失败", ex);
        }
    }

    // ------------------------------------------------------------------ 签名工具

    /**
     * HMAC-SHA256(secret, rawBody) 小写 hex。
     */
    public static String signHex(String secret, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            byte[] key = (secret == null ? "" : secret).getBytes(StandardCharsets.UTF_8);
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] digest = mac.doFinal(rawBody == null ? new byte[0] : rawBody);
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("HMAC-SHA256 计算失败", ex);
        }
    }

    /**
     * 请求头签名值：{@code sha256=<hex>}。
     */
    public static String signatureHeader(String secret, byte[] rawBody) {
        return SIGNATURE_PREFIX + signHex(secret, rawBody);
    }

    /**
     * 常量时间校验回调签名（{@code X-Zpy-Signature}，兼容省略 {@code sha256=} 前缀的纯 hex）。
     */
    public static boolean verifySignature(String secret, byte[] rawBody, String providedHeader) {
        if (providedHeader == null || providedHeader.isBlank()) {
            return false;
        }
        String provided = providedHeader.trim();
        if (provided.regionMatches(true, 0, SIGNATURE_PREFIX, 0, SIGNATURE_PREFIX.length())) {
            provided = provided.substring(SIGNATURE_PREFIX.length());
        }
        String expected = signHex(secret, rawBody);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    /** 分发结果（写库与响应共用）。 */
    public record DeliveryOutcome(String status, Integer httpStatus, String error) {
    }

    private record RawResponse(int status, String body) {
    }
}
