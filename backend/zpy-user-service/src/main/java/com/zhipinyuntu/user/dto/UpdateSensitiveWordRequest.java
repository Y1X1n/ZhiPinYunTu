package com.zhipinyuntu.user.dto;

/**
 * 修改敏感词请求（PUT /api/user/admin/system/sensitive-words/{id}，M7_CONTRACTS §2.4）：部分更新，null 表示不修改。
 *
 * @param word     敏感词（可选，去空白 1-50）
 * @param category 分类（可选，1-20）
 * @param level    风险等级（可选，HIGH / MEDIUM / LOW）
 * @param enabled  是否启用（可选）
 * @author zhipinyuntu
 */
public record UpdateSensitiveWordRequest(String word, String category, String level, Boolean enabled) {
}
