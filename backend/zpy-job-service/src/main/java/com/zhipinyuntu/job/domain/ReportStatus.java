package com.zhipinyuntu.job.domain;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;

import java.util.Locale;

/**
 * 职位举报处置状态（表 {@code job_svc.reports}，M3_CONTRACTS §3）。
 *
 * <pre>
 * PENDING ──(RESOLVE)──▶ RESOLVED
 *         └─(DISMISS)──▶ DISMISSED
 * </pre>
 *
 * @author zhipinyuntu
 */
public enum ReportStatus {

    /** 待处理。 */
    PENDING,
    /** 已处理（举报成立）。 */
    RESOLVED,
    /** 已忽略（举报不成立）。 */
    DISMISSED;

    /**
     * 解析状态参数（大小写不敏感）；非法值抛出 10002。
     */
    public static ReportStatus parse(String value) {
        if (value == null || value.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "举报状态参数不合法");
        }
        try {
            return ReportStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "举报状态参数不合法");
        }
    }
}
