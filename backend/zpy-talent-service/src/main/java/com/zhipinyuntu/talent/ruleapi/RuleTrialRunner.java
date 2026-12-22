package com.zhipinyuntu.talent.ruleapi;

import java.util.Map;

public interface RuleTrialRunner {

    String ruleSet();

    Map<String, Object> trialRun(long companyId, long batchId, Map<String, Object> configJson);
}
