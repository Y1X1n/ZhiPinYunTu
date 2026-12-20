package com.zhipinyuntu.application.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.OffsetDateTime;

/**
 * 面试会话视图（M2_CONTRACTS §1.3）：
 * {@code {inviteId, status, total, currentIndex, answeredCount, currentQuestion:{index, text, dimension,
 * followupQuestion?}, completedAt}}；{@code COMPLETED} 时仅返回 {@code {inviteId, status:"COMPLETED", total,
 * completedAt}}（不含评分 / 报告）。null 字段不输出。
 *
 * @author zhipinyuntu
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SessionView(
        long inviteId,
        String status,
        Integer total,
        Integer currentIndex,
        Integer answeredCount,
        CurrentQuestionView currentQuestion,
        OffsetDateTime completedAt) {

    /**
     * 已完成视图：{@code {inviteId, status:"COMPLETED", total, completedAt}}。
     */
    public static SessionView completed(long inviteId, int total, OffsetDateTime completedAt) {
        return new SessionView(inviteId, "COMPLETED", total, null, null, null, completedAt);
    }

    /**
     * 作答中视图。
     */
    public static SessionView inProgress(long inviteId, int total, int currentIndex, int answeredCount,
                                         CurrentQuestionView currentQuestion) {
        return new SessionView(inviteId, "IN_PROGRESS", total, currentIndex, answeredCount, currentQuestion, null);
    }
}
