package com.zhipinyuntu.fair.domain;

/**
 * 参展报名审核状态（M3_CONTRACTS §1）：PENDING →(approve)→ APPROVED / →(reject)→ REJECTED。
 *
 * @author zhipinyuntu
 */
public enum ParticipationStatus {
    /** 待审核。 */
    PENDING,
    /** 已通过。 */
    APPROVED,
    /** 已驳回（终态，不可重新报名——apply 对已存在记录返回 42004）。 */
    REJECTED
}
