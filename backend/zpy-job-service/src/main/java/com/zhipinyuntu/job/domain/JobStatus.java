package com.zhipinyuntu.job.domain;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;

import java.util.Locale;

/**
 * 职位状态机（M1_CONTRACTS §4 / PRD §6.2）。
 *
 * <pre>
 * DRAFT ──(submit)──▶ REVIEWING ──(approve)──▶ PUBLISHED ◀──(resume)── PAUSED
 *                          │                       │  └──(pause)──▶ PAUSED
 *                          └──(reject)──▶ REJECTED │
 *                     REJECTED ──(PUT/编辑后重新 submit)──▶ REVIEWING
 * PUBLISHED / PAUSED ──(HR 下线 / 管理端违规下架)──▶ OFFLINE
 * PUBLISHED ──(deadline)──▶ EXPIRED（M1 不做定时任务）
 * </pre>
 *
 * @author zhipinyuntu
 */
public enum JobStatus {

    /** 草稿（HR 可编辑、可提交）。 */
    DRAFT,
    /** 审核中（内容风控人工审核队列）。 */
    REVIEWING,
    /** 已驳回（HR 可编辑后重新提交）。 */
    REJECTED,
    /** 已发布（对外搜索/详情可见）。 */
    PUBLISHED,
    /** 已暂停（HR 暂停招聘，对外不可见，可恢复）。 */
    PAUSED,
    /** 已下线（HR 下线或管理端违规下架，终态）。 */
    OFFLINE,
    /** 已过期（到达截止日期，M1 预留）。 */
    EXPIRED;

    /**
     * 是否可编辑 / 可重新提交：仅 DRAFT / REJECTED。
     */
    public boolean editable() {
        return this == DRAFT || this == REJECTED;
    }

    /**
     * 是否对外可搜索（仅 PUBLISHED）。
     */
    public boolean searchable() {
        return this == PUBLISHED;
    }

    /**
     * 是否可暂停：仅 PUBLISHED。
     */
    public boolean canPause() {
        return this == PUBLISHED;
    }

    /**
     * 是否可恢复：仅 PAUSED。
     */
    public boolean canResume() {
        return this == PAUSED;
    }

    /**
     * 是否可由 HR 下线 / 管理端下架：PUBLISHED / PAUSED。
     */
    public boolean canOffline() {
        return this == PUBLISHED || this == PAUSED;
    }

    /**
     * 解析状态参数（大小写不敏感）；非法值抛出 10002。
     */
    public static JobStatus parse(String value) {
        if (value == null || value.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "职位状态参数不合法");
        }
        try {
            return JobStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "职位状态参数不合法");
        }
    }
}
