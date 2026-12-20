package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * HR 视角邀约详情的会话进度（有作答会话时；M2_CONTRACTS §1.2）。
 *
 * @param answeredCount 已答主问题的题数
 * @param total         题目总数
 * @param completedAt   完成时间（未完成为空）
 * @author zhipinyuntu
 */
public record SessionProgress(int answeredCount, int total, OffsetDateTime completedAt) {
}
