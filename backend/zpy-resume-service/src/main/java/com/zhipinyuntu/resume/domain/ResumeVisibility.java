package com.zhipinyuntu.resume.domain;

/**
 * 简历可见性（M4_CONTRACTS §2）。
 *
 * <ul>
 *   <li>{@link #APPLICATIONS_ONLY}：仅用于投递（默认；历史文档缺省 / 为空 / 非法值一律视同）；</li>
 *   <li>{@link #OPEN_TO_RECOMMEND}：允许 HR 在人才搜索中发现（脱敏摘要）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
public enum ResumeVisibility {

    /** 仅投递（默认）。 */
    APPLICATIONS_ONLY,
    /** 对 HR 人才搜索开放。 */
    OPEN_TO_RECOMMEND;

    /**
     * 输出 / 存储归一：仅 {@code OPEN_TO_RECOMMEND} 原样保留，其余（null、空串、历史缺省、未知值）一律 {@code APPLICATIONS_ONLY}。
     */
    public static String normalize(String value) {
        return OPEN_TO_RECOMMEND.name().equals(value) ? OPEN_TO_RECOMMEND.name() : APPLICATIONS_ONLY.name();
    }

    /**
     * 严格校验（PUT visibility 入参）：仅接受两个枚举名，区分大小写。
     */
    public static boolean isValid(String value) {
        return APPLICATIONS_ONLY.name().equals(value) || OPEN_TO_RECOMMEND.name().equals(value);
    }
}
