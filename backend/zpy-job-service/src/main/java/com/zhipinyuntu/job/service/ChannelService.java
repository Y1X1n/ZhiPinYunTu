package com.zhipinyuntu.job.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.domain.Channel;
import com.zhipinyuntu.job.dto.CallbackResponse;
import com.zhipinyuntu.job.dto.ChannelEvent;
import com.zhipinyuntu.job.dto.ChannelListItem;
import com.zhipinyuntu.job.dto.ChannelStats;
import com.zhipinyuntu.job.dto.ChannelTestResult;
import com.zhipinyuntu.job.dto.ChannelUpsertRequest;
import com.zhipinyuntu.job.dto.ChannelView;
import com.zhipinyuntu.job.error.JobErrorCode;
import com.zhipinyuntu.job.repository.ChannelRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 渠道分发管理与回传业务（CHN-01 / CHN-02，M8_CONTRACTS §5.2）。
 *
 * <ul>
 *   <li>渠道 CRUD（列表带统计且绝不返回 secret；新建 / 编辑校验 name / webhookUrl / secret）；</li>
 *   <li>测试推送 PING（同步，委托 {@link ChannelDispatchService#testPush(Channel)} 并写分发记录）；</li>
 *   <li>事件分页：dist_deliveries 与 dist_callbacks 合并后按 {@code created_at DESC, id DESC} 分页；</li>
 *   <li>回传：按 channelId 取渠道（不存在 40016）→ 原始 body 验签（缺失 / 不符 20003）→ 校验并写 dist_callbacks。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class ChannelService {

    static final int NAME_MAX_LENGTH = 50;
    static final int WEBHOOK_MAX_LENGTH = 300;
    static final int SECRET_MIN_LENGTH = 8;
    static final int SECRET_MAX_LENGTH = 64;
    static final int EXTERNAL_REF_MAX_LENGTH = 100;
    static final int CALLBACK_COUNT_MIN = 1;
    static final int CALLBACK_COUNT_MAX = 10000;
    static final Set<String> CALLBACK_EVENTS = Set.of("VIEW", "APPLICATION", "CLICK");

    private static final Comparator<ChannelEvent> EVENT_ORDER = Comparator
            .comparing(ChannelEvent::createdAt, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(ChannelEvent::id, Comparator.reverseOrder())
            .thenComparing(ChannelEvent::kind, Comparator.nullsLast(Comparator.reverseOrder()));

    private final ChannelRepository channelRepository;
    private final ChannelDispatchService channelDispatchService;
    private final ObjectMapper objectMapper;

    public ChannelService(ChannelRepository channelRepository, ChannelDispatchService channelDispatchService,
                          ObjectMapper objectMapper) {
        this.channelRepository = channelRepository;
        this.channelDispatchService = channelDispatchService;
        this.objectMapper = objectMapper;
    }

    // ------------------------------------------------------------------ 渠道 CRUD

    /**
     * 管理端渠道列表：全部渠道 + 统计（不返回 secret）。
     */
    public List<ChannelListItem> listChannels() {
        List<Channel> channels = channelRepository.listAll();
        if (channels == null || channels.isEmpty()) {
            return List.of();
        }
        Map<Long, ChannelStats> stats = channelRepository.statsByChannel();
        return channels.stream()
                .map(channel -> ChannelListItem.from(channel,
                        stats == null ? ChannelStats.empty() : stats.getOrDefault(channel.id(), ChannelStats.empty())))
                .toList();
    }

    /**
     * 新建渠道：name 1-50；webhookUrl ≤300 且 http:// / https:// 开头；secret 8-64；enabled 默认 true。
     */
    public ChannelView createChannel(ChannelUpsertRequest request) {
        if (request == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请求体不能为空");
        }
        String name = validateName(request.name());
        String webhookUrl = validateWebhookUrl(request.webhookUrl());
        String secret = validateSecret(request.secret());
        boolean enabled = request.enabled() == null || request.enabled();
        Channel saved = channelRepository.insert(name, webhookUrl, secret, enabled)
                .orElseThrow(() -> new BizException(JobErrorCode.CHANNEL_NOT_FOUND));
        return ChannelView.from(saved);
    }

    /**
     * 编辑渠道：字段可选；secret 缺省 / 空串表示不变；不存在 40016。
     */
    public ChannelView updateChannel(long id, ChannelUpsertRequest request) {
        Channel existing = requireChannel(id);
        ChannelUpsertRequest effective = request == null
                ? new ChannelUpsertRequest(null, null, null, null) : request;
        String name = effective.name() == null ? existing.name() : validateName(effective.name());
        String webhookUrl = effective.webhookUrl() == null
                ? existing.webhookUrl() : validateWebhookUrl(effective.webhookUrl());
        String secret = (effective.secret() == null || effective.secret().isBlank())
                ? existing.secret() : validateSecret(effective.secret());
        boolean enabled = effective.enabled() == null ? existing.enabled() : effective.enabled();
        Channel updated = channelRepository.update(id, name, webhookUrl, secret, enabled)
                .orElseThrow(() -> new BizException(JobErrorCode.CHANNEL_NOT_FOUND));
        return ChannelView.from(updated);
    }

    /**
     * 删除渠道（分发 / 回传记录级联删除）；不存在 40016。
     */
    public void deleteChannel(long id) {
        if (channelRepository.delete(id) == 0) {
            throw new BizException(JobErrorCode.CHANNEL_NOT_FOUND);
        }
    }

    /**
     * 测试推送：同步向渠道 webhook 发 PING 并写一条 job_id=0 / event=PING 的分发记录；渠道不存在 40016。
     */
    public ChannelTestResult testPush(long id) {
        Channel channel = requireChannel(id);
        ChannelDispatchService.DeliveryOutcome outcome = channelDispatchService.testPush(channel);
        return new ChannelTestResult(outcome.status(), outcome.httpStatus(), outcome.error());
    }

    /**
     * 渠道事件分页：分发明细与回传记录合并后按 created_at DESC, id DESC 分页；渠道不存在 40016。
     */
    public PageResult<ChannelEvent> listEvents(long id, int pageParam, int pageSizeParam) {
        requireChannel(id);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        long total = channelRepository.countDeliveries(id) + channelRepository.countCallbacks(id);
        if (total == 0) {
            return PageResult.of(0, page, pageSize, List.of());
        }
        long offset = (long) (page - 1) * pageSize;
        long need = Math.min(offset + pageSize, total);
        int fetch = (int) Math.min(need, Integer.MAX_VALUE);
        List<ChannelEvent> merged = new ArrayList<>();
        List<ChannelEvent> deliveries = channelRepository.listDeliveryEvents(id, fetch);
        if (deliveries != null) {
            merged.addAll(deliveries);
        }
        List<ChannelEvent> callbacks = channelRepository.listCallbackEvents(id, fetch);
        if (callbacks != null) {
            merged.addAll(callbacks);
        }
        merged.sort(EVENT_ORDER);
        int from = (int) Math.min(offset, merged.size());
        int to = (int) Math.min(offset + pageSize, merged.size());
        List<ChannelEvent> pageItems = from >= to ? List.of() : List.copyOf(merged.subList(from, to));
        return PageResult.of(total, page, pageSize, pageItems);
    }

    // ------------------------------------------------------------------ 回传

    /**
     * 渠道回传（POST /api/job/channels/{channelId}/callback）：
     * 渠道不存在 40016 → 原始 body 验签（缺失 / 不符 20003）→ 解析校验（event 非法 / jobId 缺失 / externalRef 超长 10002；
     * count 缺省 1 并钳制 1-10000）→ 写 dist_callbacks → {@code {received: true}}。
     */
    public CallbackResponse handleCallback(long channelId, String signatureHeader, byte[] rawBody) {
        Channel channel = requireChannel(channelId);
        if (!ChannelDispatchService.verifySignature(channel.secret(), rawBody, signatureHeader)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "签名校验失败");
        }
        byte[] body = rawBody == null ? new byte[0] : rawBody;
        JsonNode root;
        try {
            root = body.length == 0 ? null : objectMapper.readTree(body);
        } catch (Exception ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "回调请求体格式错误");
        }
        if (root == null || !root.isObject()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "回调请求体格式错误");
        }
        Long jobId = parseJobId(root.get("jobId"));
        if (jobId == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "jobId 不能为空");
        }
        String event = textOrNull(root.get("event"));
        if (event == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "event 不能为空");
        }
        event = event.trim().toUpperCase(Locale.ROOT);
        if (!CALLBACK_EVENTS.contains(event)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "event 非法");
        }
        int count = parseCount(root.get("count"));
        String externalRef = parseExternalRef(root.get("externalRef"));
        channelRepository.insertCallback(channelId, jobId, event, count, externalRef);
        return new CallbackResponse(true);
    }

    // ------------------------------------------------------------------ 内部工具

    private Channel requireChannel(long id) {
        return channelRepository.findById(id)
                .orElseThrow(() -> new BizException(JobErrorCode.CHANNEL_NOT_FOUND));
    }

    private static String validateName(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "渠道名称不能为空");
        }
        if (value.length() > NAME_MAX_LENGTH) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "渠道名称不能超过 50 个字符");
        }
        return value;
    }

    private static String validateWebhookUrl(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "Webhook 地址不能为空");
        }
        if (value.length() > WEBHOOK_MAX_LENGTH) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "Webhook 地址不能超过 300 个字符");
        }
        String lower = value.toLowerCase(Locale.ROOT);
        boolean http = lower.startsWith("http://") && value.length() > "http://".length();
        boolean https = lower.startsWith("https://") && value.length() > "https://".length();
        if (!http && !https) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "Webhook 地址必须以 http:// 或 https:// 开头");
        }
        return value;
    }

    private static String validateSecret(String raw) {
        if (raw == null || raw.length() < SECRET_MIN_LENGTH || raw.length() > SECRET_MAX_LENGTH) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "签名密钥长度需为 8-64 位");
        }
        return raw;
    }

    private static Long parseJobId(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        long value;
        if (node.isIntegralNumber() && node.canConvertToLong()) {
            value = node.asLong();
        } else if (node.isTextual()) {
            try {
                value = Long.parseLong(node.asText().trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        } else {
            return null;
        }
        return value > 0 ? value : null;
    }

    private static int parseCount(JsonNode node) {
        if (node == null || node.isNull()) {
            return CALLBACK_COUNT_MIN;
        }
        if (!node.isNumber()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "count 必须为整数");
        }
        long value = node.asLong();
        if (value < CALLBACK_COUNT_MIN) {
            return CALLBACK_COUNT_MIN;
        }
        return value > CALLBACK_COUNT_MAX ? CALLBACK_COUNT_MAX : (int) value;
    }

    private static String parseExternalRef(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "externalRef 必须为字符串");
        }
        String value = node.asText().trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > EXTERNAL_REF_MAX_LENGTH) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "externalRef 不能超过 100 个字符");
        }
        return value;
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        String text = node.asText().trim();
        return text.isEmpty() ? null : text;
    }
}
