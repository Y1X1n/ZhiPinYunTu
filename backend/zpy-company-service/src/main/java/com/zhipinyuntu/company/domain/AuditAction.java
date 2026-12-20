package com.zhipinyuntu.company.domain;

/**
 * 企业认证审核动作（追加式留痕，DEV_STANDARDS §4.5）。
 *
 * @author zhipinyuntu
 */
public enum AuditAction {
    /** 提交认证。 */
    SUBMIT,
    /** 审核通过。 */
    APPROVE,
    /** 审核驳回。 */
    REJECT
}
