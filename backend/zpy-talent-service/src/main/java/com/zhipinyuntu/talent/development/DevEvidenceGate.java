package com.zhipinyuntu.talent.development;

import com.zhipinyuntu.talent.development.model.DevModels.CompetencyInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EmployeeInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EvalInfo;
import com.zhipinyuntu.talent.development.model.DevModels.KbPackageInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PositionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.ProjectInfo;
import com.zhipinyuntu.talent.development.model.DevModels.RuleConfigInfo;
import com.zhipinyuntu.talent.development.model.DevModels.WishInfo;
import com.zhipinyuntu.talent.development.repository.DevRepository;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 发展证据完备度门禁（Java 计算，AI 无权放宽）。
 *
 * <p>历史评价严格只读表 {@code talent_official_evaluations}（由 {@link DevRepository} 保证），
 * 绝不读取未审批校准草稿或 AI 洞察线索。</p>
 */
@Component
public class DevEvidenceGate {

    private final DevRepository repository;

    public DevEvidenceGate(DevRepository repository) {
        this.repository = repository;
    }

    public record Thresholds(int minOfficialEvals, int minProjects,
                             List<String> forbiddenLabelPhrases, RuleConfigInfo ruleConfig) {
        public static Thresholds fromRuleConfig(RuleConfigInfo rc) {
            Map<String, Object> root = rc == null ? null : DevJson.mapFromJson(rc.configJson());
            Map<String, Object> nested = null;
            if (root != null) {
                if (DevJson.asMap(root.get("devGate")) != null) {
                    nested = DevJson.asMap(root.get("devGate"));
                } else if (DevJson.asMap(root.get("development")) != null) {
                    nested = DevJson.asMap(root.get("development"));
                }
            }
            int minEval = nestedInt(root, nested, "minOfficialEvals", 1);
            int minProj = nestedInt(root, nested, "minProjects", 1);
            List<String> phrases = null;
            if (root != null && root.get("forbiddenLabelPhrases") != null) {
                phrases = DevJson.stringList(root.get("forbiddenLabelPhrases"));
            } else if (nested != null && nested.get("forbiddenLabelPhrases") != null) {
                phrases = DevJson.stringList(nested.get("forbiddenLabelPhrases"));
            }
            if (phrases == null) {
                phrases = DevConstants.DEFAULT_FORBIDDEN_PHRASES;
            }
            return new Thresholds(Math.max(0, minEval), Math.max(0, minProj), phrases, rc);
        }

        private static int nestedInt(Map<String, Object> root, Map<String, Object> nested, String key, int def) {
            if (root != null && root.get(key) != null) {
                return DevJson.intOr(root.get(key), def);
            }
            if (nested != null && nested.get(key) != null) {
                return DevJson.intOr(nested.get(key), def);
            }
            return def;
        }

        public Map<String, Object> ruleSnapshotMap() {
            Map<String, Object> map = ruleConfig == null ? new LinkedHashMap<>()
                    : DevJson.mapFromJsonOrEmpty(ruleConfig.configJson());
            if (!map.containsKey("forbiddenLabelPhrases") || map.get("forbiddenLabelPhrases") == null) {
                map.put("forbiddenLabelPhrases", forbiddenLabelPhrases);
            }
            map.putIfAbsent("minOfficialEvals", minOfficialEvals);
            map.putIfAbsent("minProjects", minProjects);
            return map;
        }
    }

    public record GateResult(
            String level,
            Map<String, Object> checks,
            List<Map<String, Object>> missingItems,
            List<String> assumptions,
            long officialEvalCount,
            int minOfficialEvals,
            int projectCount,
            int minProjects,
            List<EvalInfo> officialEvaluations,
            List<ProjectInfo> verifiedProjects,
            WishInfo latestWish,
            WishInfo currentValidWish,
            List<CompetencyInfo> competencyRequirements,
            Long resolvedTargetPositionId,
            PositionInfo targetPosition,
            KbPackageInfo kbPackage,
            Thresholds thresholds) {

        public Map<String, Object> toAssessmentMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("level", level);
            m.put("checks", checks);
            m.put("missingItems", missingItems);
            m.put("officialEvalCount", officialEvalCount);
            m.put("minOfficialEvals", minOfficialEvals);
            m.put("projectCount", projectCount);
            m.put("minProjects", minProjects);
            m.put("assumptions", assumptions);
            return m;
        }
    }

    public Thresholds loadThresholds(long companyId) {
        return Thresholds.fromRuleConfig(repository.findActiveDevGateRule(companyId));
    }

    public static boolean isWishValid(WishInfo wish, LocalDate today) {
        return wish != null
                && "SUBMITTED".equals(wish.status())
                && wish.validUntil() != null
                && !wish.validUntil().isBefore(today);
    }

    /**
     * 单员工完整证据包门禁评估（用于员工详情、计划生成前证据冻结与项目补录后重算）。
     */
    public GateResult evaluate(long companyId, EmployeeInfo employee, Long targetPositionId,
                               KbPackageInfo kbPackage, Thresholds thresholds) {
        Thresholds th = thresholds != null ? thresholds : loadThresholds(companyId);
        LocalDate today = LocalDate.now();

        long officialCount = repository.countOfficialEvaluations(companyId, employee.id());
        int fetchLimit = Math.max(3, th.minOfficialEvals());
        List<EvalInfo> evals = repository.findRecentOfficialEvaluations(companyId, employee.id(), fetchLimit);
        List<ProjectInfo> projects = repository.findVerifiedProjects(companyId, employee.id());
        WishInfo latestWish = repository.findLatestWish(companyId, employee.id());
        WishInfo validWish = isWishValid(latestWish, today) ? latestWish : null;

        Long resolvedTargetId = resolveTargetPositionId(targetPositionId, validWish, latestWish, employee);
        PositionInfo targetPos = repository.findPosition(companyId, resolvedTargetId);
        if (targetPos == null) {
            targetPos = new PositionInfo(employee.positionId(), null, employee.positionName(),
                    employee.jobFamily(), employee.orgId());
        }

        List<CompetencyInfo> competencies = List.of();
        if (kbPackage != null) {
            List<CompetencyInfo> all = repository.findCompetencyItems(companyId, kbPackage.id());
            competencies = selectCompetenciesForPosition(all, targetPos);
        }

        int projectCount = projects.size();
        List<Map<String, Object>> missing = computeMissingItems(
                employee.id(), officialCount, th.minOfficialEvals(), projectCount, th.minProjects(),
                latestWish, today, !competencies.isEmpty());

        boolean hasOfficial = officialCount >= th.minOfficialEvals();
        boolean hasProject = projectCount >= th.minProjects();
        boolean hasWish = validWish != null;
        boolean hasCompetency = !competencies.isEmpty();
        String level = computeLevel(hasOfficial, hasProject, hasWish, hasCompetency);

        Map<String, Object> checks = new LinkedHashMap<>();
        checks.put("hasOfficialEval", hasOfficial);
        checks.put("hasProjectEvidence", hasProject);
        checks.put("hasValidWish", hasWish);
        checks.put("hasCompetencyStandard", hasCompetency);

        List<String> assumptions = buildAssumptions(hasProject, hasCompetency, level, validWish);

        return new GateResult(
                level, checks, missing, assumptions,
                officialCount, th.minOfficialEvals(), projectCount, th.minProjects(),
                evals, projects, latestWish, validWish, competencies,
                resolvedTargetId, targetPos, kbPackage, th);
    }

    private static Long resolveTargetPositionId(Long requestedTargetPositionId, WishInfo validWish,
                                                WishInfo latestWish, EmployeeInfo employee) {
        if (requestedTargetPositionId != null) {
            return requestedTargetPositionId;
        }
        if (validWish != null && validWish.targetPositionId() != null) {
            return validWish.targetPositionId();
        }
        return employee.positionId();
    }

    /**
     * 从锁定知识包 COMPETENCY 条目中按目标岗位匹配（优先 position_id 精确匹配，其次岗位族/通用条目）。
     */
    public static List<CompetencyInfo> selectCompetenciesForPosition(List<CompetencyInfo> all,
                                                                     PositionInfo targetPosition) {
        if (all == null || all.isEmpty() || targetPosition == null) {
            return List.of();
        }
        List<CompetencyInfo> exact = new ArrayList<>();
        for (CompetencyInfo c : all) {
            if (c.positionId() != null && c.positionId().equals(targetPosition.id())) {
                exact.add(c);
            }
        }
        if (!exact.isEmpty()) {
            return exact;
        }
        String family = targetPosition.jobFamily();
        List<CompetencyInfo> familyScoped = new ArrayList<>();
        for (CompetencyInfo c : all) {
            if (c.positionId() == null
                    && (c.jobFamily() == null || c.jobFamily().equals("*") || c.jobFamily().equals(family))) {
                familyScoped.add(c);
            }
        }
        if (!familyScoped.isEmpty()) {
            return familyScoped;
        }
        List<CompetencyInfo> byFamily = new ArrayList<>();
        for (CompetencyInfo c : all) {
            if (c.jobFamily() == null || c.jobFamily().equals("*") || c.jobFamily().equals(family)) {
                byFamily.add(c);
            }
        }
        return byFamily;
    }

    public static String computeLevel(boolean hasOfficialEval, boolean hasProjectEvidence,
                                      boolean hasValidWish, boolean hasCompetencyStandard) {
        if (!hasOfficialEval || !hasValidWish) {
            return "INSUFFICIENT";
        }
        if (hasProjectEvidence && hasCompetencyStandard) {
            return "SUFFICIENT";
        }
        return "PARTIAL";
    }

    public static List<Map<String, Object>> computeMissingItems(
            long employeeId, long officialEvalCount, int minOfficialEvals,
            long projectCount, int minProjects, WishInfo latestWish, LocalDate today,
            boolean hasCompetencyStandard) {
        List<Map<String, Object>> items = new ArrayList<>();

        if (officialEvalCount < minOfficialEvals) {
            items.add(missingItem(
                    "MISSING_OFFICIAL_EVAL",
                    "已审批正式评价不足",
                    "已审批正式评价共 " + officialEvalCount + " 期，低于门禁要求至少 " + minOfficialEvals
                            + " 期（仅采信盘点审批通过的正式快照，未审批校准与草稿不计入）",
                    "前往人才盘点完成校准与审批，写入正式评价快照",
                    "/talent/inventory"));
        }
        if (projectCount < minProjects) {
            items.add(missingItem(
                    "MISSING_PROJECT_EXP",
                    "已核实项目/关键经历不足",
                    "已核实项目与关键经历共 " + projectCount + " 条，低于门禁要求至少 " + minProjects + " 条",
                    "在员工发展详情页点击「补充已核实项目经历」补录并标记核实",
                    "/talent/development/" + employeeId));
        }
        if (!isWishValid(latestWish, today)) {
            if (latestWish != null && "SUBMITTED".equals(latestWish.status()) && latestWish.validUntil() != null) {
                items.add(missingItem(
                        "WISH_EXPIRED",
                        "本人发展意愿已过期",
                        "最新有效版本 V" + latestWish.versionNo() + " 已于 " + latestWish.validUntil() + " 过期，不能静默沿用",
                        "切换到员工本人账号在「我的发展」更新意愿有效期并提交新版本",
                        "/talent/my-development"));
            } else if (latestWish != null && "WITHDRAWN".equals(latestWish.status())) {
                items.add(missingItem(
                        "MISSING_WISH",
                        "本人已撤回发展意愿",
                        "最新意愿版本 V" + latestWish.versionNo() + " 为撤回记录，当前无生效发展意愿",
                        "由员工本人在「我的发展」重新提交意愿，或联系本人确认后由管理者代录",
                        "/talent/my-development"));
            } else {
                items.add(missingItem(
                        "MISSING_WISH",
                        "缺少本人发展意愿",
                        "尚未查询到该员工已提交且未过期的有效发展意愿",
                        "切换到员工本人账号在「我的发展」提交意愿（管理者代录需注明原因）",
                        "/talent/my-development"));
            }
        }
        if (!hasCompetencyStandard) {
            items.add(missingItem(
                    "MISSING_COMPETENCY_STANDARD",
                    "目标岗位胜任标准缺失",
                    "已发布知识包下未匹配到目标/当前岗位启用的 COMPETENCY 胜任标准条目（软条件，不影响核心门禁）",
                    "前往知识库为目标岗位维护并发布 COMPETENCY 条目，或在详情页调整目标岗位",
                    "/talent/knowledge"));
        }
        return items;
    }

    private static Map<String, Object> missingItem(String code, String label, String reason,
                                                   String actionHint, String actionRoute) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("label", label);
        m.put("reason", reason);
        m.put("actionHint", actionHint);
        m.put("actionRoute", actionRoute);
        return m;
    }

    private static List<String> buildAssumptions(boolean hasProject, boolean hasCompetency,
                                                 String level, WishInfo validWish) {
        List<String> list = new ArrayList<>();
        if ("PARTIAL".equals(level)) {
            list.add("部分证据不足，以下建议存在待核实假设");
            if (!hasProject) {
                list.add("缺少已核实项目经历，涉及项目历练的建议需结合岗位职责说明进一步核实");
            }
            if (!hasCompetency) {
                list.add("目标岗位胜任标准未配置完整，能力差距判断依据现有评价与意愿推断，需与本人核实");
            }
        }
        if (validWish != null && DevConstants.SOURCE_MANAGER_RECORDED.equals(validWish.sourceType())) {
            list.add("当前有效意愿为管理者代录（MANAGER_RECORDED），建议与员工本人核实确认");
        }
        return list;
    }
}
