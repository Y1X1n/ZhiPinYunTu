package com.zhipinyuntu.user.dto;

/**
 * 新增敏感词请求（POST /api/user/admin/system/sensitive-words，M7_CONTRACTS §2.4）。
 *
 * @param word     敏感词（必填，去空白 1-50）
 * @param category 分类（可选，缺省「违禁词」，≤20）
 * @param level    风险等级（可选，缺省 MEDIUM：HIGH / MEDIUM / LOW）
 * @author zhipinyuntu
 */
public record CreateSensitiveWordRequest(String word, String category, String level) {
}
