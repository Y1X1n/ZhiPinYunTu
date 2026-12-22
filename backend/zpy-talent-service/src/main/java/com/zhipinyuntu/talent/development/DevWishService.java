package com.zhipinyuntu.talent.development;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.development.DevEvidenceGate.GateResult;
import com.zhipinyuntu.talent.development.dto.DevDtoMapper;
import com.zhipinyuntu.talent.development.model.DevModels.EmployeeInfo;
import com.zhipinyuntu.talent.development.model.DevModels.KbPackageInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PositionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.ProjectInfo;
import com.zhipinyuntu.talent.development.model.DevModels.WishInfo;
import com.zhipinyuntu.talent.development.repository.DevRepository;
import com.zhipinyuntu.talent.development.repository.DevRepository.ProjectInsert;
import com.zhipinyuntu.talent.development.repository.DevRepository.WishInsert;
import com.zhipinyuntu.talent.error.TalentErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 发展意愿（本人填报/撤回、管理者代录）与已核实项目补录服务。
 */
@Service
public class DevWishService {

    private final DevRepository repository;
    private final TalentAccessGuard guard;
    private final TalentAuditService auditService;
    private final DevEvidenceGate evidenceGate;
    private final TransactionTemplate txTemplate;

    public DevWishService(DevRepository repository, TalentAccessGuard guard,
                          TalentAuditService auditService, DevEvidenceGate evidenceGate,
                          PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.guard = guard;
        this.auditService = auditService;
        this.evidenceGate = evidenceGate;
        this.txTemplate = DevAccessSupport.txTemplate(transactionManager);
    }

    public record ValidatedWish(Long targetPositionId, String targetDirection, String rotationScope,
                                List<String> preferredActions, String careerInterestText,
                                String concernsText, LocalDate validUntil) {
    }

    // ------------------------------------------------------------------ 本人意愿

    public Map<String, Object> getMyWish() {
        long employeeId = guard.requireSelfEmployee();
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_WISH_SELF);
        long companyId = ctx.companyId();
        LocalDate today = LocalDate.now();

        List<WishInfo> history = repository.findWishHistory(companyId, employeeId);
        WishInfo latest = history.isEmpty() ? null : history.get(0);
        WishInfo current = DevEvidenceGate.isWishValid(latest, today) ? latest : null;

        List<Map<String, Object>> historyMaps = new ArrayList<>();
        for (WishInfo w : history) {
            historyMaps.add(DevDtoMapper.wishMap(w, today));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("currentWish", DevDtoMapper.wishMap(current, today));
        data.put("history", historyMaps);
        return data;
    }

    public Map<String, Object> submitMyWish(Map<String, Object> body) {
        long employeeId = guard.requireSelfEmployee();
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_WISH_SELF);
        long companyId = ctx.companyId();
        long userId = ctx.userId();
        // 强制忽略请求体中的 employeeId，仅以会话绑定员工为准
        ValidatedWish vw = validateWishPayload(body == null ? Map.of() : body, companyId);

        Map<String, Object> data = txTemplate.execute(status -> {
            repository.advisoryLock("dev-wish:" + employeeId);
            int versionNo = repository.maxWishVersionNo(companyId, employeeId) + 1;
            long id = repository.insertWish(new WishInsert(
                    companyId, employeeId, versionNo, "SUBMITTED",
                    vw.targetPositionId(), vw.targetDirection(), vw.rotationScope(),
                    DevJson.toJson(vw.preferredActions()), vw.careerInterestText(), vw.concernsText(),
                    vw.validUntil(), DevConstants.SOURCE_EMPLOYEE_SELF, userId));

            Map<String, Object> beforeAfter = new LinkedHashMap<>();
            beforeAfter.put("versionNo", versionNo);
            beforeAfter.put("sourceType", DevConstants.SOURCE_EMPLOYEE_SELF);
            auditService.record(companyId, userId, "USER", "DEV_WISH_SUBMIT", "DEV_WISH",
                    String.valueOf(id), "本人提交发展意愿版本 v" + versionNo, beforeAfter);

            WishInfo inserted = new WishInfo(
                    id, companyId, employeeId, versionNo, "SUBMITTED",
                    vw.targetPositionId(), vw.targetDirection(), vw.rotationScope(),
                    vw.preferredActions(), vw.careerInterestText(), vw.concernsText(),
                    vw.validUntil(), DevConstants.SOURCE_EMPLOYEE_SELF, userId, OffsetDateTime.now());
            return DevDtoMapper.wishMap(inserted);
        });
        return data;
    }

    public Map<String, Object> withdrawMyWish() {
        long employeeId = guard.requireSelfEmployee();
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_WISH_SELF);
        long companyId = ctx.companyId();
        long userId = ctx.userId();
        LocalDate today = LocalDate.now();

        Map<String, Object> data = txTemplate.execute(status -> {
            repository.advisoryLock("dev-wish:" + employeeId);
            WishInfo latest = repository.findLatestWish(companyId, employeeId);
            if (latest == null) {
                throw new BizException(TalentErrorCode.DEV_WISH_INVALID, "当前没有已提交的发展意愿可撤回");
            }
            if ("WITHDRAWN".equals(latest.status())) {
                return DevDtoMapper.wishMap(latest, today);
            }
            int versionNo = repository.maxWishVersionNo(companyId, employeeId) + 1;
            String direction = latest.targetDirection();
            if (latest.targetPositionId() == null && direction == null) {
                direction = "WITHDRAWN";
            }
            long id = repository.insertWish(new WishInsert(
                    companyId, employeeId, versionNo, "WITHDRAWN",
                    latest.targetPositionId(), direction, latest.rotationScope(),
                    DevJson.toJson(latest.preferredActions() == null ? List.of() : latest.preferredActions()),
                    latest.careerInterestText(), latest.concernsText(),
                    latest.validUntil(), DevConstants.SOURCE_EMPLOYEE_SELF, userId));

            Map<String, Object> beforeAfter = new LinkedHashMap<>();
            beforeAfter.put("versionNo", versionNo);
            beforeAfter.put("fromStatus", "SUBMITTED");
            beforeAfter.put("toStatus", "WITHDRAWN");
            auditService.record(companyId, userId, "USER", "DEV_WISH_WITHDRAW", "DEV_WISH",
                    String.valueOf(id), "撤回本人发展意愿，新增版本 v" + versionNo, beforeAfter);

            WishInfo inserted = new WishInfo(
                    id, companyId, employeeId, versionNo, "WITHDRAWN",
                    latest.targetPositionId(), direction, latest.rotationScope(),
                    latest.preferredActions(), latest.careerInterestText(), latest.concernsText(),
                    latest.validUntil(), DevConstants.SOURCE_EMPLOYEE_SELF, userId, OffsetDateTime.now());
            return DevDtoMapper.wishMap(inserted, today);
        });
        return data;
    }

    // ------------------------------------------------------------------ 管理者查看/代录意愿

    public List<Map<String, Object>> listEmployeeWishes(long employeeId) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_WISH_VIEW);
        long companyId = ctx.companyId();
        EmployeeInfo emp = DevAccessSupport.requireEmployeeInCompany(repository, companyId, employeeId);
        DevAccessSupport.requireOrgScope(ctx, emp.orgId());

        List<WishInfo> history = repository.findWishHistory(companyId, employeeId);
        LocalDate today = LocalDate.now();
        List<Map<String, Object>> out = new ArrayList<>();
        for (WishInfo w : history) {
            out.add(DevDtoMapper.wishMap(w, today));
        }
        return out;
    }

    public Map<String, Object> recordEmployeeWish(long employeeId, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_DRAFT);
        long companyId = ctx.companyId();
        long userId = ctx.userId();
        EmployeeInfo emp = DevAccessSupport.requireEmployeeInCompany(repository, companyId, employeeId);
        DevAccessSupport.requireOrgScope(ctx, emp.orgId());

        Map<String, Object> safeBody = body == null ? Map.of() : body;
        String recordReason = DevJson.str(safeBody.get("recordReason"));
        if (recordReason == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "管理者代录发展意愿必须填写非空 recordReason");
        }
        ValidatedWish vw = validateWishPayload(safeBody, companyId);

        Map<String, Object> data = txTemplate.execute(status -> {
            repository.advisoryLock("dev-wish:" + employeeId);
            int versionNo = repository.maxWishVersionNo(companyId, employeeId) + 1;
            long id = repository.insertWish(new WishInsert(
                    companyId, employeeId, versionNo, "SUBMITTED",
                    vw.targetPositionId(), vw.targetDirection(), vw.rotationScope(),
                    DevJson.toJson(vw.preferredActions()), vw.careerInterestText(), vw.concernsText(),
                    vw.validUntil(), DevConstants.SOURCE_MANAGER_RECORDED, userId));

            Map<String, Object> beforeAfter = new LinkedHashMap<>();
            beforeAfter.put("versionNo", versionNo);
            beforeAfter.put("recordReason", recordReason.substring(0, Math.min(recordReason.length(), 200)));
            beforeAfter.put("sourceType", DevConstants.SOURCE_MANAGER_RECORDED);
            auditService.record(companyId, userId, "USER", "DEV_WISH_RECORD", "DEV_WISH",
                    String.valueOf(id), "管理者代录发展意愿版本 v" + versionNo, beforeAfter);

            WishInfo inserted = new WishInfo(
                    id, companyId, employeeId, versionNo, "SUBMITTED",
                    vw.targetPositionId(), vw.targetDirection(), vw.rotationScope(),
                    vw.preferredActions(), vw.careerInterestText(), vw.concernsText(),
                    vw.validUntil(), DevConstants.SOURCE_MANAGER_RECORDED, userId, OffsetDateTime.now());
            return DevDtoMapper.wishMap(inserted);
        });
        return data;
    }

    // ------------------------------------------------------------------ 管理者补录已核实项目

    public Map<String, Object> addEmployeeProject(long employeeId, Map<String, Object> body) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_DRAFT);
        long companyId = ctx.companyId();
        long userId = ctx.userId();
        EmployeeInfo emp = DevAccessSupport.requireEmployeeInCompany(repository, companyId, employeeId);
        DevAccessSupport.requireOrgScope(ctx, emp.orgId());

        Map<String, Object> safeBody = body == null ? Map.of() : body;
        String projectName = DevJson.str(safeBody.get("projectName"));
        if (projectName == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "项目名称 projectName 不能为空");
        }
        if (projectName.length() > 120) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "projectName 长度不能超过 120 字");
        }
        String roleInProject = DevJson.str(safeBody.get("roleInProject"));
        if (roleInProject == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "项目角色 roleInProject 不能为空");
        }
        if (roleInProject.length() > 80) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "roleInProject 长度不能超过 80 字");
        }
        String projectCode = DevJson.str(safeBody.get("projectCode"));
        if (projectCode == null) {
            projectCode = "PRJ-M-" + UUID.randomUUID().toString().substring(0, 12).toUpperCase();
        } else if (projectCode.length() > 64) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "projectCode 长度不能超过 64 字");
        }
        if (repository.existsProjectCode(companyId, employeeId, projectCode)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "项目编码 projectCode 已存在，请勿重复补录");
        }
        String projectType = DevJson.str(safeBody.get("projectType"));
        if (projectType == null) {
            projectType = "PROJECT";
        }
        if (projectType.length() > 32) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "projectType 长度不能超过 32 字");
        }
        LocalDate startDate = parseDateOrThrow(safeBody.get("startDate"), "startDate");
        LocalDate endDate = parseDateOrThrow(safeBody.get("endDate"), "endDate");
        if (startDate != null && endDate != null && endDate.isBefore(startDate)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "endDate 不能早于 startDate");
        }
        String outcomeSummary = DevJson.str(safeBody.get("outcomeSummary"));
        List<String> skillTags = DevJson.stringList(safeBody.get("skillTags"));

        final String finalProjectCode = projectCode;
        final String finalProjectType = projectType;
        long id = txTemplate.execute(status -> {
            long newId = repository.insertProject(new ProjectInsert(
                    companyId, employeeId, finalProjectCode, projectName, finalProjectType, roleInProject,
                    startDate, endDate, outcomeSummary, DevJson.toJson(skillTags), userId));
            auditService.record(companyId, userId, "USER", "DEV_PROJECT_ADD", "EMPLOYEE",
                    String.valueOf(employeeId), "管理者补录已核实项目记录 projectId=" + newId, null);
            return newId;
        });

        KbPackageInfo kbPackage = repository.findLockedKbPackage(companyId);
        GateResult gate = evidenceGate.evaluate(companyId, emp, null, kbPackage, null);

        ProjectInfo inserted = new ProjectInfo(
                id, employeeId, finalProjectCode, projectName, finalProjectType, roleInProject,
                startDate, endDate, outcomeSummary, "VERIFIED", "MANAGER");
        Map<String, Object> result = DevDtoMapper.projectMap(inserted);
        result.put("evidenceAssessment", gate.toAssessmentMap());
        result.put("verifiedBy", userId);
        return result;
    }

    // ------------------------------------------------------------------ 校验

    public ValidatedWish validateWishPayload(Map<String, Object> body, long companyId) {
        String rotationScope = DevJson.str(body.get("rotationScope"));
        if (rotationScope == null || !DevConstants.ROTATION_SCOPES.contains(rotationScope)) {
            throw new BizException(TalentErrorCode.DEV_WISH_INVALID,
                    "rotationScope 须为 NO_ROTATION/LOCAL_ONLY/REGIONAL/NATIONWIDE 之一");
        }

        List<Object> rawActions = DevJson.asList(body.get("preferredActions"));
        if (rawActions == null || rawActions.isEmpty()) {
            throw new BizException(TalentErrorCode.DEV_WISH_INVALID, "preferredActions 至少选择一项发展方式");
        }
        List<String> preferredActions = new ArrayList<>(new LinkedHashSet<>());
        for (Object item : rawActions) {
            String s = item == null ? null : String.valueOf(item).trim();
            if (s == null || !DevConstants.PREFERRED_ACTIONS.contains(s)) {
                throw new BizException(TalentErrorCode.DEV_WISH_INVALID,
                        "preferredActions 元素须为 TRAINING/ROTATION/PROJECT_STRETCH/MENTORING 之一");
            }
            if (!preferredActions.contains(s)) {
                preferredActions.add(s);
            }
        }

        Long targetPositionId = null;
        Object rawPos = body.get("targetPositionId");
        if (rawPos != null && !(rawPos instanceof String s && s.isBlank())) {
            try {
                targetPositionId = DevJson.toLong(rawPos);
            } catch (NumberFormatException ex) {
                throw new BizException(TalentErrorCode.DEV_WISH_INVALID, "targetPositionId 格式不正确");
            }
            if (targetPositionId == null || targetPositionId <= 0) {
                throw new BizException(TalentErrorCode.DEV_WISH_INVALID, "targetPositionId 必须为正整数岗位 ID");
            }
            PositionInfo pos = repository.findPosition(companyId, targetPositionId);
            if (pos == null) {
                throw new BizException(TalentErrorCode.DEV_WISH_INVALID, "目标岗位不存在或不属于本企业");
            }
        }

        String targetDirection = DevJson.str(body.get("targetDirection"));
        if (targetDirection != null && targetDirection.length() > 50) {
            throw new BizException(TalentErrorCode.DEV_WISH_INVALID, "targetDirection 长度不能超过 50 字");
        }
        if (targetPositionId == null && targetDirection == null) {
            throw new BizException(TalentErrorCode.DEV_WISH_INVALID,
                    "targetPositionId 与 targetDirection 至少填写一项");
        }

        LocalDate today = LocalDate.now();
        LocalDate validUntil;
        Object rawUntil = body.get("validUntil");
        if (rawUntil == null || DevJson.str(rawUntil) == null) {
            validUntil = today.plusDays(180);
        } else {
            try {
                validUntil = DevJson.toDate(rawUntil);
            } catch (Exception ex) {
                throw new BizException(TalentErrorCode.DEV_WISH_INVALID, "validUntil 日期格式不正确（yyyy-MM-dd）");
            }
        }
        if (validUntil == null
                || validUntil.isBefore(today.plusDays(7))
                || validUntil.isAfter(today.plusDays(730))) {
            throw new BizException(TalentErrorCode.DEV_WISH_INVALID,
                    "validUntil 须在 [今天+7天, 今天+730天] 范围内（含边界）");
        }

        String careerInterestText = DevJson.str(body.get("careerInterestText"));
        String concernsText = DevJson.str(body.get("concernsText"));
        if (careerInterestText != null && careerInterestText.length() > 500) {
            throw new BizException(TalentErrorCode.DEV_WISH_INVALID, "careerInterestText 长度不能超过 500 字");
        }
        if (concernsText != null && concernsText.length() > 500) {
            throw new BizException(TalentErrorCode.DEV_WISH_INVALID, "concernsText 长度不能超过 500 字");
        }

        return new ValidatedWish(targetPositionId, targetDirection, rotationScope, preferredActions,
                careerInterestText, concernsText, validUntil);
    }

    private static LocalDate parseDateOrThrow(Object raw, String fieldName) {
        if (raw == null || DevJson.str(raw) == null) {
            return null;
        }
        try {
            return DevJson.toDate(raw);
        } catch (Exception ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, fieldName + " 日期格式不正确（yyyy-MM-dd）");
        }
    }
}
