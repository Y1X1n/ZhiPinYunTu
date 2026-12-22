package com.zhipinyuntu.talent.inventory.importing;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.talent.inventory.core.model.IssueDraft;
import com.zhipinyuntu.talent.inventory.core.model.InventoryRefData;
import com.zhipinyuntu.talent.inventory.core.model.RawRowRecord;
import com.zhipinyuntu.talent.inventory.core.model.RuleSettings;
import com.zhipinyuntu.talent.inventory.core.rule.InventoryRuleEngine;
import com.zhipinyuntu.talent.inventory.core.rule.RuleEvalResult;
import com.zhipinyuntu.talent.ruleapi.RuleTrialRunner;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * INVENTORY 规则试跑器（只读内存计算，绝不写任何业务表与审计）。
 *
 * <p>类名独立于另一代理可能提供的试跑器实现，避免默认 Bean 名冲突；
 * {@code RuleConfigService} 按 {@code ruleSet()=="INVENTORY"} 从 List 中取首个匹配 Bean 调用。</p>
 */
@Component
public class InventoryImportRuleTrialRunner implements RuleTrialRunner {

    private final InventoryImportRepository repo;
    private final InventoryRuleEngine ruleEngine;

    public InventoryImportRuleTrialRunner(InventoryImportRepository repo, InventoryRuleEngine ruleEngine) {
        this.repo = repo;
        this.ruleEngine = ruleEngine;
    }

    @Override
    public String ruleSet() {
        return "INVENTORY";
    }

    @Override
    public Map<String, Object> trialRun(long companyId, long batchId, Map<String, Object> configJson) {
        if (batchId <= 0) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "INVENTORY 规则试跑必须提供 batchId");
        }
        Map<String, Object> batch = repo.findBatch(companyId, batchId);
        if (batch == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "试跑批次不存在或不属于本企业");
        }
        int rev = batch.get("currentRevision") instanceof Number n ? n.intValue() : 0;
        List<RawRowRecord> rows = rev > 0 ? repo.loadRawRows(batchId, rev, null) : List.of();
        InventoryRefData ref = new InventoryRefData(
                repo.loadOrgs(companyId), repo.loadPositions(companyId), repo.loadLevels(companyId));
        Map<String, RuleSettings> settings = RuleSettings.fromConfigJson(configJson);

        RuleEvalResult eval = ruleEngine.evaluate(rows, ref, settings);
        List<Map<String, Object>> issuePreview = new ArrayList<>();
        int limit = Math.min(100, eval.issues().size());
        for (int i = 0; i < limit; i++) {
            IssueDraft d = eval.issues().get(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ruleCode", d.ruleCode());
            m.put("severity", d.severity());
            m.put("category", d.category());
            m.put("sheetName", d.sheetName());
            m.put("rowIndex", d.rowIndex());
            m.put("bizKey", d.bizKey());
            m.put("fieldName", d.fieldName());
            m.put("detail", d.detail());
            issuePreview.add(m);
        }

        Map<String, Long> summary = eval.summaryCounts();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ruleSet", "INVENTORY");
        result.put("batchId", batchId);
        result.put("revision", rev);
        result.put("blockerCount", summary.getOrDefault("blockerCount", 0L));
        result.put("warningCount", summary.getOrDefault("warningCount", 0L));
        result.put("infoCount", summary.getOrDefault("infoCount", 0L));
        result.put("totalIssues", summary.getOrDefault("totalIssues", (long) eval.issues().size()));
        result.put("dataHash", eval.dataHash());
        result.put("issues", issuePreview);
        result.put("summaryCounts", summary);
        result.put("message", "试跑完成（仅内存计算，未修改批次规则配置或业务数据）");
        return result;
    }
}
