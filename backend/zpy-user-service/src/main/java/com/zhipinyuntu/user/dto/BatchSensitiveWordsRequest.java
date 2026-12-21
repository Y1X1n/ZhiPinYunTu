package com.zhipinyuntu.user.dto;

import java.util.List;

/**
 * 批量新增敏感词请求（POST /api/user/admin/system/sensitive-words/batch，M7_CONTRACTS §2.4）。
 *
 * @param words    敏感词列表（1-200 项，每项去空白 1-50，空白项忽略）
 * @param category 分类（可选，缺省「违禁词」）
 * @param level    风险等级（可选，缺省 MEDIUM）
 * @author zhipinyuntu
 */
public record BatchSensitiveWordsRequest(List<String> words, String category, String level) {
}
