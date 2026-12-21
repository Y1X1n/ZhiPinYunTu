package com.zhipinyuntu.user.dto;

import java.util.List;

/**
 * 内部敏感词规则响应（GET /api/user/internal/risk/sensitive-words，M7_CONTRACTS §2.4）。
 *
 * @param sensitiveEnabled 是否启用本地敏感词检测
 * @param blockOnHigh      命中高风险敏感词是否禁止提交
 * @param words            启用的敏感词（id ASC）
 * @author zhipinyuntu
 */
public record RiskRulesResponse(
        boolean sensitiveEnabled,
        boolean blockOnHigh,
        List<RiskRuleWord> words
) {

    /**
     * 内部规则敏感词条目。
     *
     * @param word     敏感词
     * @param category 分类
     * @param level    风险等级（HIGH / MEDIUM / LOW）
     */
    public record RiskRuleWord(String word, String category, String level) {
    }
}
