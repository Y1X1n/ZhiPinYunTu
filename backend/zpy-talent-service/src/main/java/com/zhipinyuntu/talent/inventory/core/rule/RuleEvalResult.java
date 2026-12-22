package com.zhipinyuntu.talent.inventory.core.rule;

import com.zhipinyuntu.talent.inventory.core.model.IssueDraft;

import java.util.List;
import java.util.Map;

public record RuleEvalResult(List<IssueDraft> issues, Map<String, Long> summaryCounts, String dataHash) {
}
