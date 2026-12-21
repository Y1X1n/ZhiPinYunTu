package com.zhipinyuntu.notify.domain;

import java.util.Optional;

/**
 * 通知偏好分类（NTF-06，M8_CONTRACTS §3.2）：5 个固定分类，枚举声明顺序即 API 返回顺序。
 *
 * <p>分类规则（{@link #classify(String)}，严格按契约前缀/精确匹配）：
 * {@code OFFER_*} → OFFER；{@code CHAT_MESSAGE} → MESSAGE；
 * {@code APPLICATION_*} / {@code INTERVIEW_*} / {@code INVITE_*} → APPLICATION；
 * {@code COMPANY_*} / {@code JOB_*} / {@code FAIR_*} / {@code MEMBER_*} → COMPANY；
 * 其余（含 {@code PLATFORM_WARNING}）→ SYSTEM。</p>
 *
 * @author zhipinyuntu
 */
public enum NotificationCategory {

    /** 投递进展、面试邀约/报告。 */
    APPLICATION("投递与面试", "投递进展、面试邀约/报告"),
    /** Offer 发放与入职。 */
    OFFER("Offer 与入职", "Offer 发放、接受/拒绝与入职相关通知"),
    /** 求职沟通与聊天消息。 */
    MESSAGE("沟通消息", "求职沟通与聊天消息"),
    /** 企业认证、职位审核、招聘会、成员。 */
    COMPANY("企业与职位", "企业认证、职位审核、招聘会、成员"),
    /** 违规警告、其他。 */
    SYSTEM("平台与系统", "违规警告、其他");

    private final String displayName;
    private final String description;

    NotificationCategory(String displayName, String description) {
        this.displayName = displayName;
        this.description = description;
    }

    /** 分类展示名称。 */
    public String displayName() {
        return displayName;
    }

    /** 分类说明。 */
    public String description() {
        return description;
    }

    /**
     * 按通知类型码归类（契约 §3.2）。
     *
     * @param type 通知类型（如 {@code APPLICATION_STATUS} / {@code CHAT_MESSAGE} / {@code PLATFORM_WARNING}）
     * @return 对应分类；null / 空白 / 未匹配类型均归入 {@link #SYSTEM}
     */
    public static NotificationCategory classify(String type) {
        if (type == null || type.isBlank()) {
            return SYSTEM;
        }
        if (type.startsWith("OFFER_")) {
            return OFFER;
        }
        if ("CHAT_MESSAGE".equals(type)) {
            return MESSAGE;
        }
        if (type.startsWith("APPLICATION_") || type.startsWith("INTERVIEW_") || type.startsWith("INVITE_")) {
            return APPLICATION;
        }
        if (type.startsWith("COMPANY_") || type.startsWith("JOB_") || type.startsWith("FAIR_")
                || type.startsWith("MEMBER_")) {
            return COMPANY;
        }
        return SYSTEM;
    }

    /**
     * 按分类码解析（严格匹配枚举名，允许首尾空白）。
     *
     * @param value 分类码（如 {@code APPLICATION}）
     * @return 对应分类；非法 / null 返回 {@link Optional#empty()}
     */
    public static Optional<NotificationCategory> from(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        String trimmed = value.trim();
        for (NotificationCategory category : values()) {
            if (category.name().equals(trimmed)) {
                return Optional.of(category);
            }
        }
        return Optional.empty();
    }
}
