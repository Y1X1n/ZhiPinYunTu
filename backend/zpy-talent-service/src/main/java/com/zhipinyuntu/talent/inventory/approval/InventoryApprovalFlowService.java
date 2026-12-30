package com.zhipinyuntu.talent.inventory.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.error.TalentErrorCode;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.ApprovalRow;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.BatchInfo;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.CalibrationInfo;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.IssueStats;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.PositionRef;
import com.zhipinyuntu.talent.inventory.approval.InventoryApprovalRepository.StagingRowInfo;
import com.zhipinyuntu.talent.inventory.core.model.ProjectFields;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.afterCommit;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.asList;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.firstText;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.longValue;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.sha256Hex;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.str;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.timestampText;
import static com.zhipinyuntu.talent.inventory.approval.InventoryApprovalSupport.toJson;

/**
 * 盘点审批流服务：提交、撤回、批准（同事务生成正式评价快照与项目归档）、驳回、审批流水查询。
 */
@Service
public class InventoryApprovalFlowService {

    private static final Set<String> SUBMITTABLE_STATUSES = Set.of("DATA_CHECKED", "CALIBRATING", "DRAFT_IMPORT");

    private final InventoryApprovalRepository repository;
    private final TalentAccessGuard guard;
    private final TalentAuditService auditService;
    private final EventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    public InventoryApprovalFlowService(InventoryApprovalRepository repository,
                                        TalentAccessGuard guard,
                                        TalentAuditService auditService,
                                        EventPublisher eventPublisher,
                                        ObjectMapper objectMapper) {
        this.repository = repository;
        this.guard = guard;
        this.auditService = auditService;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public Map<String, Object> submit(long batchId, Map<String, Object> rawBody) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_SUBMIT);
        Map<String, Object> body = rawBody == null ? Map.of() : rawBody;
        BatchInfo batch = InventoryCalibrationService.requireBatchOf(repository, ctx.companyId(), batchId);
        InventoryCalibrationService.checkBatchScope(ctx, batch);

        String fromStatus = batch.status();
        if (!SUBMITTABLE_STATUSES.contains(fromStatus)) {
            throw new BizException(TalentErrorCode.INV_BATCH_LOCKED);
        }

        IssueStats stats = repository.issueStats(batchId, batch.currentRevision());
        long empCount = stats == null ? 0L : stats.empCount();
        long openBlocker = stats == null ? 0L : stats.openBlocker();
        long openWarning = stats == null ? 0L : stats.openWarning();
        // 先判数据/异常前置条件，保证存在阻断或未 ACK 提示时稳定返回 45020（即便调用方携带旧 version）
        if (empCount == 0 || openBlocker > 0 || openWarning > 0) {
            throw new BizException(TalentErrorCode.INV_SUBMIT_PRECONDITION_FAILED,
                    "存在未处理异常，暂不能提交审批：阻断 " + openBlocker + " 个、未确认提示 " + openWarning + " 个");
        }

        long expectedVersion = resolveExpectedVersion(body, batch.version());
        if (expectedVersion != batch.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        List<CalibrationInfo> calibrations = repository.findCalibrations(batchId, batch.currentRevision());
        validateProjectRows(safeList(repository.findStagingRows(batchId, batch.currentRevision(), "PROJECT")));
        validateExistingProjects(repository.matchedProjects(ctx.companyId(), batchId, batch.currentRevision()));
        String submitHash = computeSubmitHash(batch.dataHash(), calibrations);

        int updated = repository.casSubmitBatch(batchId, expectedVersion, ctx.userId(), submitHash);
        if (updated != 1) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        String comment = truncate(str(body.get("comment")), 500);
        repository.insertApproval(ctx.companyId(), batchId, batch.currentRevision(), "SUBMIT",
                fromStatus, "PENDING_APPROVAL", ctx.userId(), roleSnapshotJson(ctx), comment, submitHash);
        auditService.record(ctx.companyId(), "INV_SUBMITTED", "INVENTORY_BATCH", String.valueOf(batchId),
                "提交盘点批次审批，批次号 " + batch.batchNo() + "，状态 " + fromStatus + " -> PENDING_APPROVAL");

        afterCommit(() -> {
            List<Long> approvers = repository.findApproverUserIds(ctx.companyId(), ctx.userId());
            if (approvers != null) {
                for (Long approverId : approvers) {
                    if (approverId != null && approverId != ctx.userId()) {
                        try {
                            eventPublisher.notifyUser(approverId, "SYSTEM", "人才盘点待审批",
                                    "批次 " + batch.batchNo() + " 已提交审批，请及时复核");
                        } catch (Exception ignored) {
                            // best-effort
                        }
                    }
                }
            }
        });

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", batchId);
        out.put("status", "PENDING_APPROVAL");
        out.put("version", expectedVersion + 1);
        out.put("submitSnapshotHash", submitHash);
        return out;
    }

    @Transactional
    public Map<String, Object> withdraw(long batchId, Map<String, Object> rawBody) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_SUBMIT);
        Map<String, Object> body = rawBody == null ? Map.of() : rawBody;
        BatchInfo batch = InventoryCalibrationService.requireBatchOf(repository, ctx.companyId(), batchId);
        InventoryCalibrationService.checkBatchScope(ctx, batch);

        if (!"PENDING_APPROVAL".equals(batch.status())) {
            throw new BizException(TalentErrorCode.INV_BATCH_LOCKED);
        }
        boolean isSubmitter = batch.submittedBy() != null && batch.submittedBy() == ctx.userId();
        boolean isHrManager = ctx.roles() != null && ctx.roles().contains("HR_MANAGER");
        if (!isSubmitter && !isHrManager) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "仅提交人或 HR 负责人可撤回盘点审批");
        }

        long expectedVersion = resolveExpectedVersion(body, batch.version());
        if (expectedVersion != batch.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        int updated = repository.casWithdrawBatch(batchId, expectedVersion);
        if (updated != 1) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        String snapshotHash = str(batch.submitSnapshotHash()) != null
                ? batch.submitSnapshotHash()
                : sha256Hex(strOr(batch.dataHash(), "") + "|withdraw|" + batch.version());
        repository.insertApproval(ctx.companyId(), batchId, batch.currentRevision(), "WITHDRAW",
                "PENDING_APPROVAL", "CALIBRATING", ctx.userId(), roleSnapshotJson(ctx),
                truncate(str(body.get("comment")), 500), snapshotHash);
        auditService.record(ctx.companyId(), "INV_WITHDRAWN", "INVENTORY_BATCH", String.valueOf(batchId),
                "撤回盘点批次审批，状态 PENDING_APPROVAL -> CALIBRATING");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", batchId);
        out.put("status", "CALIBRATING");
        out.put("version", expectedVersion + 1);
        return out;
    }

    @Transactional
    public Map<String, Object> approve(long batchId, Map<String, Object> rawBody) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_APPROVE);
        Map<String, Object> body = rawBody == null ? Map.of() : rawBody;
        BatchInfo batch = repository.findBatchForUpdate(ctx.companyId(), batchId)
                .orElseThrow(() -> new BizException(TalentErrorCode.INV_BATCH_NOT_FOUND));

        InventoryCalibrationService.checkBatchScope(ctx, batch);
        // 已批准批次幂等只读返回，不重复插入正式快照/流水
        if ("APPROVED".equals(batch.status())) {
            Map<String, Object> idempotent = new LinkedHashMap<>();
            idempotent.put("id", batchId);
            idempotent.put("status", "APPROVED");
            idempotent.put("version", batch.version());
            idempotent.put("officialCount", repository.countOfficialEvaluations(batchId));
            return idempotent;
        }
        if (!"PENDING_APPROVAL".equals(batch.status())) {
            throw new BizException(TalentErrorCode.INV_BATCH_LOCKED);
        }
        if (batch.submittedBy() != null && batch.submittedBy() == ctx.userId()) {
            throw new BizException(TalentErrorCode.INV_SELF_APPROVAL_FORBIDDEN);
        }

        long expectedVersion = resolveExpectedVersion(body, batch.version());
        if (expectedVersion != batch.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        String requestHash = firstText(body, "submitSnapshotHash", "submit_snapshot_hash");
        if (requestHash != null && !requestHash.equals(batch.submitSnapshotHash())) {
            throw new BizException(TalentErrorCode.INV_APPROVAL_SNAPSHOT_MISMATCH);
        }

        int revision = batch.currentRevision();
        List<StagingRowInfo> employeeRows = safeList(repository.findStagingRows(batchId, revision, "EMPLOYEE"));
        List<CalibrationInfo> calibrations = safeList(repository.findCalibrations(batchId, revision));
        Map<String, CalibrationInfo> calByEmp = new HashMap<>();
        for (CalibrationInfo c : calibrations) {
            if (c != null && c.employeeRowKey() != null) {
                calByEmp.put(c.employeeRowKey(), c);
            }
        }

        Map<String, Long> employeeIdByNo = new HashMap<>();
        for (StagingRowInfo row : employeeRows) {
            Map<String, Object> parsed = row.parsedJson() == null ? Map.of() : row.parsedJson();
            String empNo = str(row.bizKey()) != null ? row.bizKey() : firstText(parsed, "employee_no", "employeeNo");
            if (empNo == null) {
                continue;
            }
            empNo = empNo.trim();

            String orgCode = firstText(parsed, "org_code", "orgCode");
            Long orgId = orgCode != null
                    ? repository.findOrgIdByCode(ctx.companyId(), orgCode).orElse(null)
                    : longValue(parsed.get("org_id"), null);
            String positionCode = firstText(parsed, "position_code", "positionCode");
            PositionRef position = positionCode == null
                    ? null : repository.findPositionByCode(ctx.companyId(), positionCode).orElse(null);
            if (orgId == null || position == null) {
                throw new BizException(TalentErrorCode.INV_FILE_PARSE_FAILED,
                        "员工 " + empNo + " 的部门或岗位编码无效，无法生成正式评价");
            }

            Long employeeId = repository.findEmployeeId(ctx.companyId(), empNo).orElse(null);
            if (employeeId == null) {
                String displayName = firstText(parsed, "display_name", "displayName");
                if (displayName == null) {
                    displayName = "员工" + empNo;
                }
                String jobFamily = str(position.jobFamily()) != null
                        ? position.jobFamily() : firstText(parsed, "job_family", "jobFamily");
                String jobLevel = firstText(parsed, "job_level", "jobLevel");
                repository.insertEmployee(ctx.companyId(), truncate(empNo, 32), truncate(displayName, 40), orgId,
                        position.id(), truncate(strOr(jobFamily, "GENERAL"), 40), truncate(strOr(jobLevel, ""), 20));
                employeeId = repository.findEmployeeId(ctx.companyId(), empNo).orElse(null);
            }
            if (employeeId == null) {
                throw new BizException(TalentErrorCode.INV_FILE_PARSE_FAILED, "员工建档失败：" + empNo);
            }
            employeeIdByNo.put(empNo, employeeId);

            CalibrationInfo cal = calByEmp.get(empNo);
            String basePerf = cal != null && cal.basePerf() != null
                    ? cal.basePerf() : firstText(parsed, "performance_rating", "performanceRating");
            String basePot = cal != null && cal.basePotential() != null
                    ? cal.basePotential() : firstText(parsed, "potential_level", "potentialLevel");
            String baseReady = cal != null && cal.baseReadiness() != null
                    ? cal.baseReadiness() : firstText(parsed, "readiness", "successor_readiness", "successorReadiness");

            String effPerf = cal != null && cal.proposedPerf() != null ? cal.proposedPerf() : basePerf;
            String effPot = cal != null && cal.proposedPotential() != null ? cal.proposedPotential() : basePot;
            String effReady = cal != null && cal.proposedReadiness() != null ? cal.proposedReadiness() : baseReady;

            Long supersedesId = repository.findSupersedesId(employeeId, batchId).orElse(null);
            repository.insertOfficialEvaluation(ctx.companyId(), employeeId, batchId, revision,
                    strOr(batch.periodLabel(), ""), strOr(effPerf, ""), strOr(effPot, ""), effReady,
                    row.rawJson() == null ? "{}" : row.rawJson(),
                    cal == null ? null : cal.id(), ctx.userId(), supersedesId);
        }

        // 项目经历同步进员工项目主档
        List<StagingRowInfo> projectRows = safeList(repository.findStagingRows(batchId, revision, "PROJECT"));
        validateProjectRows(projectRows);
        for (StagingRowInfo row : projectRows) {
            Map<String, Object> parsed = row.parsedJson() == null ? Map.of() : row.parsedJson();
            String empNo = firstText(parsed, "employee_no", "employeeNo");
            if (empNo == null) {
                empNo = str(row.bizKey());
            }
            Long employeeId = empNo == null ? null : employeeIdByNo.get(empNo);
            if (employeeId == null && empNo != null) {
                employeeId = repository.findEmployeeId(ctx.companyId(), empNo).orElse(null);
            }
            if (employeeId == null) {
                continue;
            }
            String projectCode = firstText(parsed, "project_code", "projectCode");
            if (projectCode == null) {
                projectCode = "PRJ-IMP-" + row.id();
            }
            String projectName = firstText(parsed, "project_name", "projectName");
            String roleInProject = firstText(parsed, "role_in_project", "roleInProject");
            String projectType = firstText(parsed, "project_type", "projectType");
            String outcomeSummary = firstText(parsed, "outcome_summary", "outcomeSummary");
            Object tagsRaw = parsed.containsKey("skill_tags") ? parsed.get("skill_tags") : parsed.get("skillTags");
            List<Object> skillTags = normalizeSkillTags(tagsRaw);

            repository.insertProject(ctx.companyId(), employeeId, projectCode,
                    strOr(projectName, "导入项目"),
                    projectType, strOr(roleInProject, "参与成员"),
                    ProjectFields.date(parsed, "start_date", "startDate"),
                    ProjectFields.date(parsed, "end_date", "endDate"),
                    outcomeSummary, toJson(objectMapper, skillTags),
                    batchId, ctx.userId());
        }

        // Read after insert as well. A concurrent importer may have won ON CONFLICT.
        if (!projectRows.isEmpty()) {
            var matches = repository.matchedProjects(ctx.companyId(), batchId, revision);
            validateExistingProjects(matches);
            long unverified = matches.stream().filter(m -> "UNVERIFIED".equals(m.verification())).count();
            if (unverified > 0 && repository.verifyMatchedProjects(ctx.companyId(), batchId, revision, ctx.userId()) != unverified) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            if (matches.size() != projectRows.size()
                    || repository.recordProjectSources(ctx.companyId(),batchId,revision) != projectRows.size()) {
                throw new BizException(TalentErrorCode.INV_SUBMIT_PRECONDITION_FAILED, "项目经历与导入行未能一一对应");
            }
        }

        int updated = repository.casApproveBatch(batchId, expectedVersion, ctx.userId());
        if (updated != 1) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        String snapshotHash = str(batch.submitSnapshotHash()) != null
                ? batch.submitSnapshotHash()
                : sha256Hex(strOr(batch.dataHash(), "") + "|approve|" + expectedVersion);
        repository.insertApproval(ctx.companyId(), batchId, revision, "APPROVE",
                "PENDING_APPROVAL", "APPROVED", ctx.userId(), roleSnapshotJson(ctx),
                truncate(str(body.get("comment")), 500), snapshotHash);
        auditService.record(ctx.companyId(), "INV_APPROVED", "INVENTORY_BATCH", String.valueOf(batchId),
                "审批通过盘点批次 " + batch.batchNo() + "，正式评价生效");

        long officialCount = repository.countOfficialEvaluations(batchId);
        if (batch.submittedBy() != null) {
            long submitterId = batch.submittedBy();
            afterCommit(() -> {
                try {
                    eventPublisher.notifyUser(submitterId, "SYSTEM", "人才盘点审批通过",
                            "批次 " + batch.batchNo() + " 已审批生效，正式评价快照已生成");
                } catch (Exception ignored) {
                    // 通知失败不影响审批结果
                }
            });
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", batchId);
        out.put("status", "APPROVED");
        out.put("version", expectedVersion + 1);
        out.put("officialCount", officialCount);
        return out;
    }

    @Transactional
    public Map<String, Object> reject(long batchId, Map<String, Object> rawBody) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_APPROVE);
        Map<String, Object> body = rawBody == null ? Map.of() : rawBody;
        BatchInfo batch = InventoryCalibrationService.requireBatchOf(repository, ctx.companyId(), batchId);
        InventoryCalibrationService.checkBatchScope(ctx, batch);

        if (!"PENDING_APPROVAL".equals(batch.status())) {
            throw new BizException(TalentErrorCode.INV_BATCH_LOCKED);
        }
        if (batch.submittedBy() != null && batch.submittedBy() == ctx.userId()) {
            throw new BizException(TalentErrorCode.INV_SELF_APPROVAL_FORBIDDEN);
        }

        String comment = str(body.get("comment"));
        if (comment == null || comment.trim().length() < 5) {
            throw new BizException(TalentErrorCode.INV_REJECT_REASON_REQUIRED);
        }
        comment = truncate(comment.trim(), 500);

        long expectedVersion = resolveExpectedVersion(body, batch.version());
        if (expectedVersion != batch.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        int updated = repository.casRejectBatch(batchId, expectedVersion, comment);
        if (updated != 1) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        String snapshotHash = str(batch.submitSnapshotHash()) != null
                ? batch.submitSnapshotHash()
                : sha256Hex(strOr(batch.dataHash(), "") + "|reject|" + expectedVersion);
        repository.insertApproval(ctx.companyId(), batchId, batch.currentRevision(), "REJECT",
                "PENDING_APPROVAL", "REJECTED", ctx.userId(), roleSnapshotJson(ctx), comment, snapshotHash);
        auditService.record(ctx.companyId(), "INV_REJECTED", "INVENTORY_BATCH", String.valueOf(batchId),
                "驳回盘点批次 " + batch.batchNo() + "，状态 PENDING_APPROVAL -> REJECTED");

        if (batch.submittedBy() != null) {
            long submitterId = batch.submittedBy();
            String batchNo = batch.batchNo();
            afterCommit(() -> {
                try {
                    eventPublisher.notifyUser(submitterId, "SYSTEM", "人才盘点审批被驳回",
                            "批次 " + batchNo + " 已被驳回，请修改校准或数据后重新提交");
                } catch (Exception ignored) {
                    // best-effort
                }
            });
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", batchId);
        out.put("status", "REJECTED");
        out.put("version", expectedVersion + 1);
        return out;
    }

    public List<Map<String, Object>> listApprovals(long batchId) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.INV_VIEW);
        BatchInfo batch = InventoryCalibrationService.requireBatchOf(repository, ctx.companyId(), batchId);
        InventoryCalibrationService.checkBatchScope(ctx, batch);
        List<ApprovalRow> rows = safeList(repository.findApprovals(batchId));
        List<Map<String, Object>> out = new ArrayList<>();
        for (ApprovalRow r : rows) {
            if (r == null) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.id());
            m.put("revision", r.revision());
            m.put("action", r.action());
            m.put("fromStatus", r.fromStatus());
            m.put("toStatus", r.toStatus());
            m.put("operatorId", r.operatorId());
            m.put("operatorName", str(r.operatorName()) != null ? r.operatorName() : "用户" + r.operatorId());
            m.put("comment", r.comment());
            m.put("createdAt", timestampText(r.createdAt()));
            out.add(m);
        }
        return out;
    }

    private String computeSubmitHash(String dataHash, List<CalibrationInfo> calibrations) {
        List<CalibrationInfo> sorted = new ArrayList<>(calibrations == null ? List.of() : calibrations);
        sorted.sort(Comparator.comparing(c -> c.employeeRowKey() == null ? "" : c.employeeRowKey()));
        List<Map<String, Object>> canonical = new ArrayList<>();
        for (CalibrationInfo c : sorted) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("employeeRowKey", c.employeeRowKey());
            row.put("basePerf", c.basePerf());
            row.put("basePotential", c.basePotential());
            row.put("baseReadiness", c.baseReadiness());
            row.put("proposedPerf", c.proposedPerf());
            row.put("proposedPotential", c.proposedPotential());
            row.put("proposedReadiness", c.proposedReadiness());
            row.put("reasonCode", c.reasonCode());
            canonical.add(row);
        }
        String hashInput = (dataHash == null ? "" : dataHash) + "|" + toJson(objectMapper, canonical);
        return sha256Hex(hashInput);
    }

    private String roleSnapshotJson(TalentContext ctx) {
        return toJson(objectMapper, new TreeSet<>(ctx.roles() == null ? Set.of() : ctx.roles()));
    }

    private long resolveExpectedVersion(Map<String, Object> body, long currentVersion) {
        Long v = longValue(body.get("expectedVersion"), longValue(body.get("expected_version"), null));
        return v == null ? currentVersion : v;
    }

    private static String strOr(String s, String fallback) {
        return s == null ? fallback : s;
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max);
    }

    private static <T> List<T> safeList(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static void validateProjectRows(List<StagingRowInfo> rows) {
        var keys = new java.util.HashSet<List<String>>();
        for (var row : rows) {
            Map<String,Object> parsed = row.parsedJson() == null ? Map.of() : row.parsedJson();
            String error = ProjectFields.lengthError(parsed);
            try {
                var start = ProjectFields.date(parsed, "start_date", "startDate");
                var end = ProjectFields.date(parsed, "end_date", "endDate");
                if (start != null && end != null && end.isBefore(start)) error = "项目结束日期早于开始日期";
            } catch (java.time.format.DateTimeParseException invalid) {
                error = "请核对项目日期，格式为 YYYY-MM-DD";
            }
            String employee = firstText(parsed, "employee_no", "employeeNo");
            String code = firstText(parsed, "project_code", "projectCode");
            if (employee != null && code != null && !keys.add(List.of(employee, code))) {
                error = "同一员工的项目编码重复";
            }
            if (error != null) throw new BizException(TalentErrorCode.INV_SUBMIT_PRECONDITION_FAILED,
                    "暂存行 " + row.id() + " " + error);
        }
    }

    static void validateExistingProjects(List<InventoryApprovalRepository.ProjectMatch> matches) {
        for (var match : matches) {
            var parsed = match.incoming();
            List<String> diff = new ArrayList<>();
            if (!Objects.equals(strOr(firstText(parsed,"project_name","projectName"),"导入项目"),match.name())) diff.add("名称");
            if (!Objects.equals(firstText(parsed,"project_type","projectType"),match.type())) diff.add("类型");
            if (!Objects.equals(strOr(firstText(parsed,"role_in_project","roleInProject"),"参与成员"),match.role())) diff.add("角色");
            if (!Objects.equals(firstText(parsed,"outcome_summary","outcomeSummary"),match.outcome())) diff.add("成果");
            // Missing on just one side is a conflict, including legacy rows without imported dates.
            if (!Objects.equals(ProjectFields.date(parsed, "start_date", "startDate"), match.startDate())) diff.add("开始日期");
            if (!Objects.equals(ProjectFields.date(parsed, "end_date", "endDate"), match.endDate())) diff.add("结束日期");
            var tags = normalizeSkillTags(parsed.getOrDefault("skill_tags",parsed.get("skillTags")));
            if (!new java.util.HashSet<>(tags).equals(new java.util.HashSet<>(normalizeSkillTags(match.tags())))) diff.add("技能标签");
            if (!diff.isEmpty()) throw new BizException(TalentErrorCode.INV_SUBMIT_PRECONDITION_FAILED,
                    "暂存行 " + match.rowId() + " 与同编码项目的" + String.join("、",diff) + "不一致，请核实后重新导入");
        }
    }

    private static List<Object> normalizeSkillTags(Object raw) {
        List<Object> out = new ArrayList<>();
        if (raw instanceof List<?>) {
            for (Object o : asList(raw)) {
                String s = str(o);
                if (s != null) {
                    out.add(s);
                }
            }
        } else if (raw != null) {
            for (String part : String.valueOf(raw).split("[,，、]")) {
                String s = str(part);
                if (s != null) {
                    out.add(s);
                }
            }
        }
        return out;
    }
}
