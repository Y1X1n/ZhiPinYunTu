package com.zhipinyuntu.talent.inventory.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.error.TalentErrorCode;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.BatchInfo;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.CalibrationInfo;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.StagingRowInfo;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.firstText;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.longValue;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.parseList;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.str;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.timestampText;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.toJson;

/**
 * 盘点校准草稿服务：保存草稿（强制理由与依据）、查询当前 revision 校准列表。
 */
@Service
public class InventoryCalibrationService {

    public static final Set<String> REASON_CODES = Set.of(
            "EVIDENCE_SUPPLEMENT", "PROJECT_PERFORMANCE", "CROSS_TEAM_CALIBRATION", "DATA_CORRECTION", "OTHER");

    private static final Set<String> EDITABLE_STATUSES = Set.of(
            "DRAFT_IMPORT", "DATA_CHECKED", "CALIBRATING", "REJECTED");
    private static final Set<String> PERF_LEVELS = Set.of("S", "A", "B", "C", "D");
    private static final Set<String> POTENTIAL_LEVELS = Set.of("HIGH", "MEDIUM", "LOW");
    private static final Set<String> READINESS_LEVELS = Set.of("READY_NOW", "READY_1Y", "READY_2Y", "NOT_READY");

    private final InventoryApprovalRepository repository;
    private final TalentAccessGuard guard;
    private final TalentAuditService auditService;
    private final ObjectMapper objectMapper;

    public InventoryCalibrationService(InventoryApprovalRepository repository,
                                       TalentAccessGuard guard,
                                       TalentAuditService auditService,
                                       ObjectMapper objectMapper) {
        this.repository = repository;
        this.guard = guard;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    public List<Map<String, Object>> listCalibrations(long batchId) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_VIEW);
        BatchInfo batch = requireBatch(ctx.companyId(), batchId);
        checkBatchScope(ctx, batch);
        List<CalibrationInfo> list = repository.findCalibrations(batchId, batch.currentRevision());
        List<Map<String, Object>> out = new ArrayList<>();
        if (list != null) {
            for (CalibrationInfo info : list) {
                out.add(toCalibrationMap(info, objectMapper));
            }
        }
        return out;
    }

    @Transactional
    public Map<String, Object> saveCalibration(long batchId, String employeeNo, Map<String, Object> rawBody) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_CALIBRATE);
        BatchInfo batch = requireBatch(ctx.companyId(), batchId);
        checkBatchScope(ctx, batch);

        if (!EDITABLE_STATUSES.contains(batch.status())) {
            throw new BizException(TalentErrorCode.INV_BATCH_LOCKED);
        }

        String empKey = str(employeeNo);
        if (empKey == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "员工工号不能为空");
        }

        StagingRowInfo row = repository.findEmployeeStagingRow(batchId, batch.currentRevision(), empKey)
                .orElseThrow(() -> new BizException(CommonErrorCode.PARAM_INVALID, "员工工号不在当前批次底表中"));

        if (!ctx.allCompanyScope()) {
            Long orgId = resolveRowOrgId(row.parsedJson(), ctx.companyId());
            if (orgId == null || !ctx.canAccessOrg(orgId)) {
                throw new BizException(CommonErrorCode.FORBIDDEN, "员工不在您的管辖部门范围内");
            }
        }

        Map<String, Object> body = rawBody == null ? Map.of() : rawBody;
        Map<String, Object> parsed = row.parsedJson() == null ? Map.of() : row.parsedJson();

        String basePerf = firstText(parsed, "performance_rating", "performanceRating");
        String basePotential = firstText(parsed, "potential_level", "potentialLevel");
        String baseReadiness = firstText(parsed, "readiness", "successor_readiness", "successorReadiness");

        String proposedPerf = resolveProposed(body, "proposedPerf", "proposed_perf", basePerf, this::normalizePerf);
        String proposedPotential = resolveProposed(body, "proposedPotential", "proposed_potential", basePotential, this::normalizePotential);
        String proposedReadiness = resolveProposed(body, "proposedReadiness", "proposed_readiness", baseReadiness, this::normalizeReadiness);

        boolean changed = !Objects.equals(proposedPerf, basePerf)
                || !Objects.equals(proposedPotential, basePotential)
                || !Objects.equals(proposedReadiness, baseReadiness);
        if (!changed) {
            throw new BizException(TalentErrorCode.INV_CALIBRATION_REASON_REQUIRED);
        }

        String reasonCode = firstText(body, "reasonCode", "reason_code");
        String reasonDetail = firstText(body, "reasonDetail", "reason_detail");
        String evidenceNote = firstText(body, "evidenceNote", "evidence_note");
        if (reasonCode == null || !REASON_CODES.contains(reasonCode)
                || reasonDetail == null || reasonDetail.trim().length() < 10
                || evidenceNote == null || evidenceNote.trim().length() < 10) {
            throw new BizException(TalentErrorCode.INV_CALIBRATION_REASON_REQUIRED);
        }

        List<String> attachmentKeys = parseAttachmentKeys(body);
        String reasonDetailTrim = truncate(reasonDetail.trim(), 1000);
        String evidenceNoteTrim = truncate(evidenceNote.trim(), 1000);

        repository.upsertCalibration(
                ctx.companyId(), batchId, batch.currentRevision(), empKey,
                basePerf, basePotential, baseReadiness,
                proposedPerf, proposedPotential, proposedReadiness,
                reasonCode, reasonDetailTrim, evidenceNoteTrim,
                toJson(objectMapper, attachmentKeys), ctx.userId());

        long batchVersion = batch.version();
        if (shouldMarkCalibrating(batch.status())) {
            int updated = repository.markBatchCalibrating(batchId);
            if (updated > 0) {
                batchVersion = batch.version() + 1;
            }
        }

        auditService.record(ctx.companyId(), "INV_CALIBRATED", "INVENTORY_BATCH", String.valueOf(batchId),
                "保存盘点校准草稿，对象工号 " + empKey + "，批次状态 CALIBRATING");

        Map<String, Object> result = repository.findCalibration(batchId, batch.currentRevision(), empKey)
                .map(info -> toCalibrationMap(info, objectMapper))
                .orElseGet(() -> fallbackSavedMap(empKey, basePerf, basePotential, baseReadiness,
                        proposedPerf, proposedPotential, proposedReadiness,
                        reasonCode, reasonDetailTrim, evidenceNoteTrim, attachmentKeys, parsed));
        result.put("batchVersion", batchVersion);
        return result;
    }

    private boolean shouldMarkCalibrating(String status) {
        return "DRAFT_IMPORT".equals(status) || "DATA_CHECKED".equals(status) || "REJECTED".equals(status);
    }

    private Long resolveRowOrgId(Map<String, Object> parsed, long companyId) {
        Long direct = longValue(parsed.get("org_id"), longValue(parsed.get("orgId"), null));
        if (direct != null) {
            return direct;
        }
        String orgCode = firstText(parsed, "org_code", "orgCode");
        return orgCode == null ? null : repository.findOrgIdByCode(companyId, orgCode).orElse(null);
    }

    private String resolveProposed(Map<String, Object> body, String camelKey, String snakeKey,
                                   String baseValue, java.util.function.Function<String, String> normalizer) {
        Object raw = body.containsKey(camelKey) ? body.get(camelKey) : body.get(snakeKey);
        String text = str(raw);
        if (text == null) {
            return baseValue;
        }
        return normalizer.apply(text);
    }

    private String normalizePerf(String v) {
        if (v == null) {
            return null;
        }
        String perf = v.trim().toUpperCase(Locale.ROOT);
        if (!PERF_LEVELS.contains(perf)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "拟调整绩效等级须为 S/A/B/C/D");
        }
        return perf;
    }

    private String normalizePotential(String v) {
        if (v == null) {
            return null;
        }
        String potential = switch (v.trim()) {
            case "高", "HIGH" -> "HIGH";
            case "中", "MEDIUM" -> "MEDIUM";
            case "低", "LOW" -> "LOW";
            default -> v.trim().toUpperCase(Locale.ROOT);
        };
        if (!POTENTIAL_LEVELS.contains(potential)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "拟调整潜力等级须为 高/中/低");
        }
        return potential;
    }

    private String normalizeReadiness(String v) {
        if (v == null) {
            return null;
        }
        String readiness = switch (v.trim()) {
            case "即战" -> "READY_NOW";
            case "1年", "1年内", "一年内", "0-1年" -> "READY_1Y";
            case "2年", "2年内", "两年内" -> "READY_2Y";
            case "暂不推荐" -> "NOT_READY";
            default -> v.trim().toUpperCase(Locale.ROOT);
        };
        if (!READINESS_LEVELS.contains(readiness)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "拟调整准备度须为 即战/1年/2年/暂不推荐");
        }
        return readiness;
    }

    private List<String> parseAttachmentKeys(Map<String, Object> body) {
        Object raw = body.containsKey("attachmentKeys") ? body.get("attachmentKeys") : body.get("attachment_keys");
        List<String> keys = new ArrayList<>();
        if (raw == null) {
            return keys;
        }
        if (!(raw instanceof List<?> rawList)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "附件标识必须为数组");
        }
        for (Object item : rawList) {
            String key = str(item);
            if (key == null || !key.startsWith("talent/evidence/") || key.contains("..")) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "附件标识不合法");
            }
            keys.add(key);
        }
        return keys;
    }

    static Map<String, Object> toCalibrationMap(CalibrationInfo info, ObjectMapper mapper) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", info.id());
        map.put("employeeRowKey", info.employeeRowKey());
        map.put("employeeNo", info.employeeRowKey());
        map.put("basePerf", info.basePerf());
        map.put("basePotential", info.basePotential());
        map.put("baseReadiness", info.baseReadiness());
        map.put("proposedPerf", info.proposedPerf());
        map.put("proposedPotential", info.proposedPotential());
        map.put("proposedReadiness", info.proposedReadiness());
        map.put("reasonCode", info.reasonCode());
        map.put("reasonDetail", info.reasonDetail());
        map.put("evidenceNote", info.evidenceNote());
        map.put("attachmentKeys", parseList(mapper, info.attachmentKeysJson()));
        map.put("version", info.version());
        map.put("createdAt", timestampText(info.createdAt()));
        map.put("updatedAt", timestampText(info.updatedAt()));
        map.put("displayName", info.displayName() == null ? "" : info.displayName());
        map.put("orgName", info.orgName() == null ? "" : info.orgName());
        return map;
    }

    private Map<String, Object> fallbackSavedMap(String empKey, String basePerf, String basePotential, String baseReadiness,
                                                String proposedPerf, String proposedPotential, String proposedReadiness,
                                                String reasonCode, String reasonDetail, String evidenceNote,
                                                List<String> attachmentKeys, Map<String, Object> parsed) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", null);
        map.put("employeeRowKey", empKey);
        map.put("employeeNo", empKey);
        map.put("basePerf", basePerf);
        map.put("basePotential", basePotential);
        map.put("baseReadiness", baseReadiness);
        map.put("proposedPerf", proposedPerf);
        map.put("proposedPotential", proposedPotential);
        map.put("proposedReadiness", proposedReadiness);
        map.put("reasonCode", reasonCode);
        map.put("reasonDetail", reasonDetail);
        map.put("evidenceNote", evidenceNote);
        map.put("attachmentKeys", new ArrayList<>(attachmentKeys));
        map.put("version", 0L);
        map.put("createdAt", null);
        map.put("updatedAt", null);
        map.put("displayName", str(parsed.get("display_name")) == null ? "" : str(parsed.get("display_name")));
        map.put("orgName", "");
        return map;
    }

    static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max);
    }

    static BatchInfo requireBatchOf(InventoryApprovalRepository repository, long companyId, long batchId) {
        return repository.findBatch(companyId, batchId)
                .orElseThrow(() -> new BizException(TalentErrorCode.INV_BATCH_NOT_FOUND));
    }

    static void checkBatchScope(TalentContext ctx, BatchInfo batch) {
        // 批次查询已按租户过滤；此处再比对一次 company_id 做纵深防御，防其他入口按 id 直查
        if (batch.companyId() != ctx.companyId()) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (!ctx.allCompanyScope()) {
            Long scopeOrgId = batch.scopeOrgId();
            if (scopeOrgId == null || !ctx.canAccessOrg(scopeOrgId)) {
                throw new BizException(CommonErrorCode.FORBIDDEN);
            }
        }
    }

    private BatchInfo requireBatch(long companyId, long batchId) {
        return requireBatchOf(repository, companyId, batchId);
    }
}
