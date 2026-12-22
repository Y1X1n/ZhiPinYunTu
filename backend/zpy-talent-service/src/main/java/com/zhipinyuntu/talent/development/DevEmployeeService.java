package com.zhipinyuntu.talent.development;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.development.DevEvidenceGate.GateResult;
import com.zhipinyuntu.talent.development.DevEvidenceGate.Thresholds;
import com.zhipinyuntu.talent.development.dto.DevDtoMapper;
import com.zhipinyuntu.talent.development.model.DevModels.CompetencyInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EmployeeInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EvalInfo;
import com.zhipinyuntu.talent.development.model.DevModels.KbPackageInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PositionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.WishInfo;
import com.zhipinyuntu.talent.development.repository.DevRepository;
import com.zhipinyuntu.talent.development.repository.DevRepository.LatestPlanRef;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 员工发展总览与证据详情服务（仅 dev:view 管理者按范围访问）。
 */
@Service
public class DevEmployeeService {

    private final DevRepository repository;
    private final TalentAccessGuard guard;
    private final DevEvidenceGate evidenceGate;

    public DevEmployeeService(DevRepository repository, TalentAccessGuard guard,
                              DevEvidenceGate evidenceGate) {
        this.repository = repository;
        this.guard = guard;
        this.evidenceGate = evidenceGate;
    }

    public PageResult<Map<String, Object>> listEmployees(Long orgId, String keyword,
                                                         String evidenceLevel, String status,
                                                         int page, int pageSize) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_VIEW);
        long companyId = ctx.companyId();
        if (orgId != null) {
            DevAccessSupport.requireOrgScope(ctx, orgId);
        }
        int safePage = PageResult.clampPage(page);
        int safeSize = PageResult.clampPageSize(pageSize, 20);

        List<EmployeeInfo> employees = repository.findScopedEmployees(
                companyId, ctx.allCompanyScope(), ctx.orgIds(), orgId, keyword);
        if (employees.isEmpty()) {
            return PageResult.of(0, safePage, safeSize, List.of());
        }

        LocalDate today = LocalDate.now();
        Thresholds th = evidenceGate.loadThresholds(companyId);
        Map<Long, Long> evalCounts = safeLongMap(repository.countOfficialEvaluationsByCompany(companyId));
        Map<Long, EvalInfo> latestEvals = safeEvalMap(repository.findLatestOfficialEvaluationMap(companyId));
        Map<Long, Long> projectCounts = safeLongMap(repository.countVerifiedProjectsByCompany(companyId));
        Map<Long, WishInfo> latestWishes = repository.findLatestWishMap(companyId);
        if (latestWishes == null) {
            latestWishes = Map.of();
        }
        Map<Long, LatestPlanRef> latestPlans = repository.findLatestPlanRefMap(companyId);
        if (latestPlans == null) {
            latestPlans = Map.of();
        }
        Map<Long, PositionInfo> positions = repository.findAllPositionMap(companyId);
        if (positions == null) {
            positions = Map.of();
        }

        KbPackageInfo kbPackage = repository.findLockedKbPackage(companyId);
        List<CompetencyInfo> allCompetencies = kbPackage == null
                ? List.of()
                : repository.findCompetencyItems(companyId, kbPackage.id());
        if (allCompetencies == null) {
            allCompetencies = List.of();
        }

        final List<CompetencyInfo> compSource = allCompetencies;
        Map<Long, List<CompetencyInfo>> compCache = new HashMap<>();
        String levelFilter = normalizeFilter(evidenceLevel);
        String statusFilter = normalizeFilter(status);

        List<Map<String, Object>> filtered = new ArrayList<>();
        for (EmployeeInfo emp : employees) {
            long officialCount = evalCounts.getOrDefault(emp.id(), 0L);
            long projCount = projectCounts.getOrDefault(emp.id(), 0L).longValue();
            WishInfo latestWish = latestWishes.get(emp.id());
            WishInfo validWish = DevEvidenceGate.isWishValid(latestWish, today) ? latestWish : null;

            Long targetPosId = (validWish != null && validWish.targetPositionId() != null)
                    ? validWish.targetPositionId() : emp.positionId();
            PositionInfo targetPos = positions.get(targetPosId);
            if (targetPos == null) {
                targetPos = new PositionInfo(emp.positionId(), null, emp.positionName(),
                        emp.jobFamily(), emp.orgId());
            }

            final PositionInfo resolvedTargetPos = targetPos;
            List<CompetencyInfo> matchedComp = compCache.computeIfAbsent(
                    resolvedTargetPos.id(), k -> DevEvidenceGate.selectCompetenciesForPosition(compSource, resolvedTargetPos));
            boolean hasCompetency = !matchedComp.isEmpty();

            boolean hasOfficial = officialCount >= th.minOfficialEvals();
            boolean hasProject = projCount >= th.minProjects();
            boolean hasWish = validWish != null;
            String level = DevEvidenceGate.computeLevel(hasOfficial, hasProject, hasWish, hasCompetency);
            int missingCount = DevEvidenceGate.computeMissingItems(
                    emp.id(), officialCount, th.minOfficialEvals(), projCount, th.minProjects(),
                    latestWish, today, hasCompetency).size();

            if (levelFilter != null && !levelFilter.equals(level)) {
                continue;
            }
            LatestPlanRef latestPlan = latestPlans.get(emp.id());
            String latestPlanStatus = latestPlan == null ? null : latestPlan.status();
            if (statusFilter != null) {
                if ("NONE".equalsIgnoreCase(statusFilter) || "NO_PLAN".equalsIgnoreCase(statusFilter)) {
                    if (latestPlanStatus != null) {
                        continue;
                    }
                } else if (!statusFilter.equals(latestPlanStatus)) {
                    continue;
                }
            }

            EvalInfo latestEval = latestEvals.get(emp.id());
            String wishDirection = null;
            if (validWish != null) {
                if (validWish.targetDirection() != null) {
                    wishDirection = validWish.targetDirection();
                } else if (validWish.targetPositionId() != null) {
                    PositionInfo wp = positions.get(validWish.targetPositionId());
                    wishDirection = wp == null ? null : wp.positionName();
                }
            }

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("employeeId", emp.id());
            item.put("employeeNo", emp.employeeNo());
            item.put("displayName", emp.displayName());
            item.put("orgId", emp.orgId());
            item.put("orgName", emp.orgName());
            item.put("positionId", emp.positionId());
            item.put("positionName", emp.positionName());
            item.put("jobFamily", emp.jobFamily());
            item.put("jobLevel", emp.jobLevel());
            item.put("officialEvalCount", officialCount);
            item.put("latestPerf", latestEval == null ? null : latestEval.performanceRating());
            item.put("latestPotential", latestEval == null ? null : latestEval.potentialLevel());
            item.put("latestPeriod", latestEval == null ? null : latestEval.periodLabel());
            item.put("hasValidWish", hasWish);
            item.put("wishDirection", wishDirection);
            item.put("evidenceLevel", level);
            item.put("missingCount", missingCount);
            item.put("latestPlanId", latestPlan == null ? null : latestPlan.planId());
            item.put("latestPlanStatus", latestPlanStatus);
            filtered.add(item);
        }

        int total = filtered.size();
        int from = Math.min((safePage - 1) * safeSize, total);
        int to = Math.min(from + safeSize, total);
        List<Map<String, Object>> pageItems = new ArrayList<>(filtered.subList(from, to));
        return PageResult.of(total, safePage, safeSize, pageItems);
    }

    public Map<String, Object> getEmployeeDetail(long employeeId, Long requestedTargetPositionId) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_VIEW);
        long companyId = ctx.companyId();
        EmployeeInfo emp = DevAccessSupport.requireEmployeeInCompany(repository, companyId, employeeId);
        DevAccessSupport.requireOrgScope(ctx, emp.orgId());

        KbPackageInfo kbPackage = repository.findLockedKbPackage(companyId);
        GateResult gate = evidenceGate.evaluate(companyId, emp, requestedTargetPositionId, kbPackage, null);
        LocalDate today = LocalDate.now();

        List<Map<String, Object>> officialEvaluations = new ArrayList<>();
        List<EvalInfo> evals = gate.officialEvaluations();
        int limit = Math.min(3, evals.size());
        for (int i = 0; i < limit; i++) {
            officialEvaluations.add(DevDtoMapper.evalMap(evals.get(i)));
        }

        List<Map<String, Object>> projects = new ArrayList<>();
        for (var p : gate.verifiedProjects()) {
            projects.add(DevDtoMapper.projectMap(p));
        }

        List<WishInfo> history = repository.findWishHistory(companyId, employeeId);
        List<Map<String, Object>> wishes = new ArrayList<>();
        for (WishInfo w : history) {
            wishes.add(DevDtoMapper.wishMap(w, today));
        }

        List<Map<String, Object>> competencyRequirements = new ArrayList<>();
        for (CompetencyInfo c : gate.competencyRequirements()) {
            competencyRequirements.add(DevDtoMapper.competencyMap(c));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("employee", DevDtoMapper.employeeBrief(emp));
        data.put("officialEvaluations", officialEvaluations);
        data.put("projects", projects);
        data.put("wishes", wishes);
        data.put("competencyRequirements", competencyRequirements);
        data.put("targetPositionId", gate.resolvedTargetPositionId());
        data.put("evidenceAssessment", gate.toAssessmentMap());
        data.put("currentWish", DevDtoMapper.wishMap(gate.currentValidWish(), today));
        data.put("latestWish", DevDtoMapper.wishMap(gate.latestWish(), today));
        return data;
    }

    private static String normalizeFilter(String s) {
        return s == null || s.isBlank() || "ALL".equalsIgnoreCase(s.trim()) ? null : s.trim();
    }

    private static Map<Long, Long> safeLongMap(Map<Long, Long> m) {
        return m == null ? Map.of() : m;
    }

    private static Map<Long, EvalInfo> safeEvalMap(Map<Long, EvalInfo> m) {
        return m == null ? Map.of() : m;
    }
}
