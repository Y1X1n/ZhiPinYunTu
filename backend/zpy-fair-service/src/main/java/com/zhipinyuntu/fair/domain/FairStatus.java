package com.zhipinyuntu.fair.domain;

/**
 * 招聘会状态机（M3_CONTRACTS §1）：DRAFT →(publish)→ PUBLISHED →(offline)→ OFFLINE。
 *
 * @author zhipinyuntu
 */
public enum FairStatus {
    /** 草稿（仅管理端可见）。 */
    DRAFT,
    /** 已发布（公开可见、HR 可报名）。 */
    PUBLISHED,
    /** 已下线（不可编辑、公开不可见）。 */
    OFFLINE
}
