package com.zhipinyuntu.user.domain;

/**
 * 用户角色（PRD §2.1 / 七、ACC-01）：求职者 / 企业 HR / 平台管理员。
 *
 * <p>注册接口仅允许 SEEKER / HR；ADMIN 由 {@code AdminUserInitializer} 初始化。</p>
 *
 * @author zhipinyuntu
 */
public enum UserRole {

    /** 求职者（应聘端）。 */
    SEEKER,
    /** 企业 HR（招聘端）。 */
    HR,
    /** 平台管理员（管理端）。 */
    ADMIN
}
