package com.zhipinyuntu.talent.rulecfg;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.error.TalentErrorCode;
import com.zhipinyuntu.talent.kb.KbRepository;
import com.zhipinyuntu.talent.ruleapi.RuleTrialRunner;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class RuleConfigService {

    private final KbRepository repository;
    private final TalentAccessGuard guard;
    private final TalentAuditService auditService;
    private final List<RuleTrialRunner> runners;
    private final ObjectMapper objectMapper;

    public RuleConfigService(KbRepository repository, TalentAccessGuard guard,
                             TalentAuditService auditService, List<RuleTrialRunner> runners,
                             ObjectMapper objectMapper) {
        this.repository = repository;
        this.guard = guard;
        this.auditService = auditService;
        this.runners = runners == null ? List.of() : List.copyOf(runners);
        this.objectMapper = objectMapper;
    }

    public List<Map<String, Object>> listRules(String ruleSet) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_VIEW);
        String normalized = ruleSet == null || ruleSet.isBlank() ? null : ruleSet.trim();
        if (normalized != null && !RuleConfigValidator.isValidRuleSet(normalized)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "ruleSet 仅允许 INVENTORY/COACH_SCORE/DEV_GATE");
        }
        boolean canManage = ctx.hasPermission(TalentPermissionCatalog.KB_MANAGE);
        return repository.findRules(ctx.companyId(), normalized, !canManage, false)
                .stream().map(this::toRuleMap).toList();
    }

    @Transactional
    public Map<String, Object> createRule(Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_MANAGE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        String rawRuleSet = text(safeBody.get("ruleSet"));
        if (rawRuleSet == null || rawRuleSet.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "ruleSet 必填");
        }
        String ruleSet = rawRuleSet.trim();
        if (!RuleConfigValidator.isValidRuleSet(ruleSet)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "ruleSet 仅允许 INVENTORY/COACH_SCORE/DEV_GATE");
        }

        repository.lockAdvisory("talent-rule-version:" + ctx.companyId() + ":" + ruleSet);
        Map<String, Object> config;
        Long fromConfigId = toLongOrNull(safeBody.get("fromConfigId"));
        if (fromConfigId != null) {
            KbRepository.RuleRow source = requireRule(ctx.companyId(), fromConfigId, false);
            if (!ruleSet.equals(source.ruleSet())) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "fromConfigId 的规则集与 ruleSet 不一致");
            }
            config = parseMap(source.configJson());
        } else {
            config = repository.findActiveRule(ctx.companyId(), ruleSet)
                    .map(row -> parseMap(row.configJson()))
                    .orElseGet(() -> defaultConfig(ruleSet));
        }
        if (safeBody.get("configJson") != null) {
            config = parseConfigInput(safeBody.get("configJson"));
        }

        List<String> errors = RuleConfigValidator.validate(ruleSet, config);
        if (!errors.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, String.join("；", errors));
        }
        int versionNo = repository.nextRuleVersion(ctx.companyId(), ruleSet);
        long id = repository.insertRule(ctx.companyId(), ruleSet, versionNo, writeJson(config), ctx.userId());
        auditService.record(ctx.companyId(), "RULE_CONFIG_CREATE", "RULE_CONFIG", String.valueOf(id),
                "新建 " + ruleSet + " 草稿规则 v" + versionNo);
        return toRuleMap(requireRule(ctx.companyId(), id, false));
    }

    @Transactional
    public Map<String, Object> updateRule(long id, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_MANAGE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        KbRepository.RuleRow current = requireRule(ctx.companyId(), id, true);
        if (!"DRAFT".equals(current.status())) {
            throw new BizException(TalentErrorCode.TALENT_KB_STATE_INVALID, "仅 DRAFT 草稿规则配置可编辑");
        }
        if (!safeBody.containsKey("configJson") || safeBody.get("configJson") == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "configJson 必填");
        }
        Map<String, Object> config = parseConfigInput(safeBody.get("configJson"));
        List<String> errors = RuleConfigValidator.validate(current.ruleSet(), config);
        if (!errors.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, String.join("；", errors));
        }
        long expectedVersion = requireVersion(safeBody);
        int updated = repository.updateRuleDraft(ctx.companyId(), id, writeJson(config), expectedVersion);
        if (updated != 1) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        auditService.record(ctx.companyId(), "RULE_CONFIG_UPDATE", "RULE_CONFIG", String.valueOf(id),
                "更新 " + current.ruleSet() + " 草稿规则参数");
        return toRuleMap(requireRule(ctx.companyId(), id, false));
    }

    /**
     * 纯只读试跑：不加事务、不写审计、不改 config_json，绝不落任何业务表。
     */
    public Map<String, Object> trialRun(long id, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_MANAGE);
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        KbRepository.RuleRow rule = requireRule(ctx.companyId(), id, false);
        Long batchId = toLongOrNull(safeBody.get("batchId"));

        RuleTrialRunner runner = runners.stream()
                .filter(r -> r != null && Objects.equals(r.ruleSet(), rule.ruleSet()))
                .findFirst().orElse(null);

        if ("INVENTORY".equals(rule.ruleSet())) {
            if (batchId == null) {
                throw new BizException(CommonErrorCode.PARAM_MISSING,
                        "INVENTORY 规则试跑必须提供 batchId");
            }
            if (runner == null) {
                throw new BizException(CommonErrorCode.PARAM_MISSING,
                        "未找到 INVENTORY 的 RuleTrialRunner 试跑器 Bean（需要支持 batchId 的试跑器）");
            }
        }

        if (batchId != null) {
            KbRepository.BatchScopeRow batch = repository.findInventoryBatchScope(ctx.companyId(), batchId)
                    .orElseThrow(() -> new BizException(CommonErrorCode.PARAM_INVALID,
                            "试跑批次不存在或不属于本企业: " + batchId));
            if (!ctx.allCompanyScope()) {
                guard.requireOrg(ctx, batch.scopeOrgId());
            }
        }

        Map<String, Object> config = new LinkedHashMap<>(parseMap(rule.configJson()));
        if (safeBody.get("sampleInput") instanceof Map<?, ?> sampleInput) {
            config.put("trialInput", sampleInput);
        }
        if (runner == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING,
                    "未找到 ruleSet=" + rule.ruleSet() + " 的 RuleTrialRunner Bean");
        }

        Map<String, Object> output = runner.trialRun(ctx.companyId(), batchId == null ? 0L : batchId, config);
        Map<String, Object> result = output == null ? new LinkedHashMap<>() : new LinkedHashMap<>(output);
        result.putIfAbsent("ruleSet", rule.ruleSet());
        result.put("ruleConfigId", rule.id());
        result.put("versionNo", rule.versionNo());
        return result;
    }

    @Transactional
    public Map<String, Object> publishRule(long id, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_PUBLISH);
        KbRepository.RuleRow current = requireRule(ctx.companyId(), id, true);
        if (!"DRAFT".equals(current.status())) {
            throw new BizException(TalentErrorCode.TALENT_KB_STATE_INVALID, "仅 DRAFT 草稿规则可发布");
        }
        repository.lockAdvisory("talent-rule-publish:" + ctx.companyId() + ":" + current.ruleSet());
        Map<String, Object> config = parseMap(current.configJson());
        List<String> errors = RuleConfigValidator.validate(current.ruleSet(), config);
        if (!errors.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, String.join("；", errors));
        }
        boolean isActive = body == null || body.get("isActive") == null
                || toBoolean(body.get("isActive"));
        if (isActive) {
            repository.deactivateOtherRules(ctx.companyId(), current.ruleSet(), id);
        }
        int updated = repository.publishRule(ctx.companyId(), id, isActive, ctx.userId());
        if (updated != 1) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        auditService.record(ctx.companyId(), "RULE_CONFIG_PUBLISH", "RULE_CONFIG", String.valueOf(id),
                "发布 " + current.ruleSet() + " 规则 v" + current.versionNo() + (isActive ? " 并激活" : ""));
        return toRuleMap(requireRule(ctx.companyId(), id, false));
    }

    private KbRepository.RuleRow requireRule(long companyId, long id, boolean forUpdate) {
        return repository.findRule(companyId, id, forUpdate)
                .orElseThrow(() -> new BizException(CommonErrorCode.PARAM_INVALID, "规则配置不存在: " + id));
    }

    private Map<String, Object> toRuleMap(KbRepository.RuleRow row) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", row.id());
        map.put("ruleSet", row.ruleSet());
        map.put("versionNo", row.versionNo());
        map.put("configJson", parseMap(row.configJson()));
        map.put("status", row.status());
        map.put("isActive", row.isActive());
        map.put("version", row.version());
        map.put("publishedAt", row.publishedAt());
        map.put("createdBy", row.createdBy());
        map.put("publishedBy", row.publishedBy());
        return map;
    }

    private Map<String, Object> parseConfigInput(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            return toStringMap(map);
        }
        if (raw instanceof String text) {
            try {
                Map<String, Object> parsed = objectMapper.readValue(text,
                        new TypeReference<Map<String, Object>>() { });
                if (parsed != null) {
                    return parsed;
                }
            } catch (Exception ignored) {
                // fall through
            }
        }
        throw new BizException(CommonErrorCode.PARAM_INVALID, "configJson 必须为 JSON 对象");
    }

    private Map<String, Object> parseMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> map = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() { });
            return map == null ? new LinkedHashMap<>() : map;
        } catch (Exception ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "配置 JSON 解析失败");
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "configJson 序列化失败");
        }
    }

    private Map<String, Object> defaultConfig(String ruleSet) {
        return switch (ruleSet) {
            case "INVENTORY" -> DefaultRuleConfigs.inventory();
            case "COACH_SCORE" -> DefaultRuleConfigs.coachScore();
            case "DEV_GATE" -> DefaultRuleConfigs.devGate();
            default -> new LinkedHashMap<>();
        };
    }

    private static long requireVersion(Map<String, Object> body) {
        Object raw = body.get("version");
        if (raw == null) {
            raw = body.get("expectedVersion");
        }
        Long value = toLongOrNull(raw);
        if (value == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "version 必填（乐观锁版本）");
        }
        return value;
    }

    private static Long toLongOrNull(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Number n) return n.longValue();
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) return null;
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "整数参数格式错误: " + text);
        }
    }

    private static boolean toBoolean(Object raw) {
        if (raw instanceof Boolean b) return b;
        if (raw instanceof Number n) return n.intValue() != 0;
        if (raw != null) {
            String s = String.valueOf(raw).trim();
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
        }
        throw new BizException(CommonErrorCode.PARAM_INVALID, "布尔参数格式错误");
    }

    private static Map<String, Object> toStringMap(Map<?, ?> map) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            result.put(String.valueOf(e.getKey()), e.getValue());
        }
        return result;
    }

    private static String text(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }
}
