package com.zhipinyuntu.hub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.hub.dto.HubTaskItem;
import com.zhipinyuntu.hub.repository.HubTaskRepository;
import com.zhipinyuntu.hub.repository.HubTaskRepository.HubTaskRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * 中枢任务观测业务（HUB-05，M4_CONTRACTS §3.3）：
 * 管理端分页查询 {@code hub_svc.hub_tasks}（status / taskType 精确过滤、keyword 对 biz_id 模糊），
 * 按 created_at DESC；{@code output} JSONB 解析为 JSON 对象（可为 null）。
 *
 * @author zhipinyuntu
 */
@Service
public class HubTaskAdminService {

    private static final Logger log = LoggerFactory.getLogger(HubTaskAdminService.class);

    /** 默认每页条数。 */
    static final int DEFAULT_PAGE_SIZE = 10;

    /** 任务状态全集。 */
    static final List<String> STATUSES = List.of("PENDING", "RUNNING", "DONE", "FAILED");

    /** 任务类型全集。 */
    public static final List<String> TASK_TYPES = List.of(
            HubTaskRepository.TASK_TYPE_MATCH_EVALUATE,
            HubTaskRepository.TASK_TYPE_INTERVIEW_QUESTIONS,
            HubTaskRepository.TASK_TYPE_INTERVIEW_EVALUATE,
            HubTaskRepository.TASK_TYPE_TALENT_COACH_EVALUATE,
            HubTaskRepository.TASK_TYPE_TALENT_INVENTORY_INSIGHT,
            HubTaskRepository.TASK_TYPE_TALENT_DEV_PLAN);

    private final HubTaskRepository hubTaskRepository;
    private final ObjectMapper objectMapper;

    public HubTaskAdminService(HubTaskRepository hubTaskRepository, ObjectMapper objectMapper) {
        this.hubTaskRepository = hubTaskRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * 任务观测分页查询。
     *
     * @param statusParam   状态：空=全部；非空仅支持 PENDING / RUNNING / DONE / FAILED（非法 10002）
     * @param taskTypeParam 任务类型：空=全部；非空仅支持 MATCH_EVALUATE / INTERVIEW_QUESTIONS / INTERVIEW_EVALUATE /
     *                      TALENT_COACH_EVALUATE / TALENT_INVENTORY_INSIGHT / TALENT_DEV_PLAN（非法 10002）
     * @param keyword       业务 id 关键词（去空白后对 biz_id 做 ILIKE，空=不过滤）
     * @param pageParam     页码（默认 1，小于 1 按 1）
     * @param pageSizeParam 每页条数（小于 1 取默认 10，最大 100）
     */
    @Transactional(readOnly = true)
    public PageResult<HubTaskItem> listTasks(String statusParam, String taskTypeParam, String keyword,
                                             int pageParam, int pageSizeParam) {
        String status = normalizeStatus(statusParam);
        String taskType = normalizeTaskType(taskTypeParam);
        String keywordPattern = toLikePattern(keyword);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, DEFAULT_PAGE_SIZE);

        long total = hubTaskRepository.countByFilter(status, taskType, keywordPattern);
        List<HubTaskItem> items = total == 0
                ? List.of()
                : hubTaskRepository.findByFilter(status, taskType, keywordPattern, pageSize,
                                (long) (page - 1) * pageSize)
                        .stream()
                        .map(this::toItem)
                        .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 原始行 → 对外条目：output JSONB 文本解析为 JSON 对象（空/解析失败为 null 并记日志），时间转为带时区 ISO 时间。
     */
    HubTaskItem toItem(HubTaskRow row) {
        return new HubTaskItem(
                row.id(),
                row.taskType(),
                row.bizId(),
                row.status(),
                row.retryCount(),
                row.errorMsg(),
                row.traceId(),
                parseOutput(row.outputJson()),
                toOffsetDateTime(row.createdAt()),
                toOffsetDateTime(row.updatedAt()));
    }

    private JsonNode parseOutput(String outputJson) {
        if (outputJson == null || outputJson.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(outputJson);
            return node == null || node.isNull() ? null : node;
        } catch (JsonProcessingException ex) {
            log.warn("中枢任务 output JSON 解析失败，按 null 输出: {}", ex.getOriginalMessage());
            return null;
        }
    }

    private static OffsetDateTime toOffsetDateTime(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneId.systemDefault());
    }

    /**
     * 状态过滤参数归一：null / 空白视为不过滤；非空必须精确为 PENDING / RUNNING / DONE / FAILED，否则 10002。
     */
    static String normalizeStatus(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (!STATUSES.contains(trimmed)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "状态参数仅支持 PENDING / RUNNING / DONE / FAILED");
        }
        return trimmed;
    }

    /**
     * 任务类型参数归一：null / 空白视为不过滤；非空必须为约定六种类型之一，否则 10002。
     */
    static String normalizeTaskType(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (!TASK_TYPES.contains(trimmed)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "任务类型仅支持 MATCH_EVALUATE / INTERVIEW_QUESTIONS / INTERVIEW_EVALUATE / "
                            + "TALENT_COACH_EVALUATE / TALENT_INVENTORY_INSIGHT / TALENT_DEV_PLAN");
        }
        return trimmed;
    }

    /**
     * 关键词转 ILIKE 模式：去空白后为空返回 null（不过滤）；转义 {@code \ % _} 后包裹 {@code %...%}。
     */
    static String toLikePattern(String keyword) {
        if (keyword == null || keyword.trim().isEmpty()) {
            return null;
        }
        String escaped = keyword.trim()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }
}
