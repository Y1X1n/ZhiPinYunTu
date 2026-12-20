package com.zhipinyuntu.company.domain;

/**
 * 企业认证状态（M1_CONTRACTS §2）：DRAFT → REVIEWING → APPROVED / REJECTED（驳回后可修改重提）。
 *
 * @author zhipinyuntu
 */
public enum CertStatus {
    /** 草稿（未提交）。 */
    DRAFT,
    /** 审核中。 */
    REVIEWING,
    /** 认证通过。 */
    APPROVED,
    /** 已驳回（可修改后重新提交）。 */
    REJECTED
}
