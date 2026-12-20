package com.zhipinyuntu.hub.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.OffsetDateTime;

/**
 * 中枢任务观测条目（{@code GET /api/hub/admin/tasks}，M4_CONTRACTS §3.3 HUB-05 响应 items 元素）。
 *
 * <p>{@code output} 为 {@code hub_tasks.output} JSONB 解析后的 JSON 对象（可为 null）；
 * {@code createdAt} / {@code updatedAt} 为 ISO-8601 带时区时间。</p>
 *
 * @param id         任务 id
 * @param taskType   任务类型：MATCH_EVALUATE / INTERVIEW_QUESTIONS / INTERVIEW_EVALUATE
 * @param bizId      业务 id（如投递 id / 面试 id）
 * @param status     任务状态：PENDING / RUNNING / DONE / FAILED
 * @param retryCount 已重试次数
 * @param errorMsg   失败原因（可为 null）
 * @param traceId    链路追踪 id（可为 null）
 * @param output     任务输出摘要（解析后的 JSON 对象，可为 null）
 * @param createdAt  创建时间
 * @param updatedAt  更新时间
 * @author zhipinyuntu
 */
public record HubTaskItem(
        long id,
        String taskType,
        String bizId,
        String status,
        int retryCount,
        String errorMsg,
        String traceId,
        JsonNode output,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
}
