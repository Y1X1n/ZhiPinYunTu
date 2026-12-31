package com.zhipinyuntu.talent.development;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.trace.TraceContext;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.config.TalentProperties;
import com.zhipinyuntu.talent.development.DevActionGuard.GuardOutcome;
import com.zhipinyuntu.talent.development.DevActionGuard.ManualDraftResult;
import com.zhipinyuntu.talent.development.DevEvidenceGate.GateResult;
import com.zhipinyuntu.talent.development.DevEvidenceGate.Thresholds;
import com.zhipinyuntu.talent.development.dto.DevDtoMapper;
import com.zhipinyuntu.talent.development.dto.EmployeeSharedPlanView;
import com.zhipinyuntu.talent.development.model.DevModels.CommInfo;
import com.zhipinyuntu.talent.development.model.DevModels.FollowUp;
import com.zhipinyuntu.talent.development.model.DevModels.CompetencyInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EmployeeInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EvalInfo;
import com.zhipinyuntu.talent.development.model.DevModels.KbPackageInfo;
import com.zhipinyuntu.talent.development.model.DevModels.MeasureInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PlanInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PositionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.ProjectInfo;
import com.zhipinyuntu.talent.development.model.DevModels.RevisionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.RuleConfigInfo;
import com.zhipinyuntu.talent.development.model.DevModels.WishInfo;
import com.zhipinyuntu.talent.development.repository.DevRepository;
import com.zhipinyuntu.talent.development.repository.DevRepository.CommInsert;
import com.zhipinyuntu.talent.development.repository.DevRepository.PlanCompletionUpdate;
import com.zhipinyuntu.talent.development.repository.DevRepository.PlanInsert;
import com.zhipinyuntu.talent.development.repository.DevRepository.PlanQuery;
import com.zhipinyuntu.talent.error.TalentErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 员工发展建议生成、内部 AI 输入/回写、双栏编辑、定稿共享、修订、沟通与导出服务。
 */
@Service
public class DevPlanService {

    private static final Logger log = LoggerFactory.getLogger(DevPlanService.class);
    private static final Set<String> SHARED_STATUSES = Set.of("CONFIRMED", "COMMUNICATED");

    @org.springframework.beans.factory.annotation.Value("${zpy.talent.pause-action-followup:false}")
    private boolean pauseActionFollowUp;

    private final DevRepository repository;
    private final TalentAccessGuard guard;
    private final TalentAuditService auditService;
    private final DevEvidenceGate evidenceGate;
    private final DevActionGuard actionGuard;
    private final DevOfflineGenerator offlineGenerator;
    private final TalentProperties properties;
    private final EventPublisher eventPublisher;
    private final TransactionTemplate txTemplate;

    public DevPlanService(DevRepository repository, TalentAccessGuard guard,
                          TalentAuditService auditService, DevEvidenceGate evidenceGate,
                          DevActionGuard actionGuard, DevOfflineGenerator offlineGenerator,
                          TalentProperties properties, EventPublisher eventPublisher,
                          PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.guard = guard;
        this.auditService = auditService;
        this.evidenceGate = evidenceGate;
        this.actionGuard = actionGuard;
        this.offlineGenerator = offlineGenerator;
        this.properties = properties;
        this.eventPublisher = eventPublisher;
        this.txTemplate = DevAccessSupport.txTemplate(transactionManager);
    }

    private record CreateOutcome(long planId, String planNo, long employeeId, int versionNo,
                                 String status, String generationStatus, String evidenceLevel,
                                 String taskToken, boolean reused, Map<String, Object> snapshot) {
        Map<String, Object> toSummaryMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", planId);
            m.put("planNo", planNo);
            m.put("employeeId", employeeId);
            m.put("versionNo", versionNo);
            m.put("status", status);
            m.put("generationStatus", generationStatus);
            m.put("evidenceLevel", evidenceLevel);
            if (reused) {
                m.put("idempotentReplay", true);
            }
            return m;
        }
    }

    // ================================================================== 1. 创建生成任务

    /**
     * 创建发展建议生成任务。
     *
     * <p>幂等与防双击实现：① 持久幂等——请求头 {@code Idempotency-Key}（或 body.idempotencyKey）
     * 写入冻结 {@code evidence_snapshot.idempotencyKey}，同事务 advisory lock 内外双重查询复用已有计划；
     * ② 无显式幂等键时，3 秒窗口内同员工、同目标岗位、同基础意愿的 {@code GENERATING} 任务直接复用返回。
     * 以上均在员工级 PG 事务 advisory lock（{@code dev-plan-create:{employeeId}}）内串行执行，
     * 配合 {@code max(version_no)+1} 与唯一约束 {@code uk_dev_plans_version} 杜绝并发重复版本。</p>
     *
     * <p>Kafka 事件在 {@link TransactionTemplate#execute} 提交返回后（afterCommit）发送。</p>
     */
    public Map<String, Object> createPlan(Map<String, Object> rawBody, String idempotencyKeyHeader) {
        Map<String, Object> body = rawBody == null ? Map.of() : rawBody;
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_DRAFT);
        long companyId = ctx.companyId();

        Long employeeIdObj;
        try {
            employeeIdObj = DevJson.toLong(body.get("employeeId"));
        } catch (NumberFormatException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "employeeId 必须为数字");
        }
        if (employeeIdObj == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "employeeId 不能为空");
        }
        long employeeId = employeeIdObj;
        if (employeeId <= 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "employeeId 必须为正整数");
        }

        EmployeeInfo emp = DevAccessSupport.requireEmployeeInCompany(repository, companyId, employeeId);
        DevAccessSupport.requireOrgScope(ctx, emp.orgId());

        String idempotencyKey = DevJson.str(idempotencyKeyHeader);
        if (idempotencyKey == null) {
            idempotencyKey = DevJson.str(body.get("idempotencyKey"));
        }
        if (idempotencyKey == null) {
            idempotencyKey = DevJson.str(body.get("Idempotency-Key"));
        }
        if (idempotencyKey != null && idempotencyKey.length() > 100) {
            idempotencyKey = idempotencyKey.substring(0, 100);
        }

        // 快速幂等预检（事务外只读）：同 Idempotency-Key 直接复用已有计划
        if (idempotencyKey != null) {
            PlanInfo existing = repository.findPlanByIdempotencyKey(companyId, employeeId, idempotencyKey);
            if (existing != null) {
                return reusedSummary(existing).toSummaryMap();
            }
        }

        final String finalIdemKey = idempotencyKey;
        Long reqTargetPositionId = parseOptionalLong(body.get("targetPositionId"), "targetPositionId");
        Long reqWishId = body.get("wishId") != null
                ? parseOptionalLong(body.get("wishId"), "wishId")
                : parseOptionalLong(body.get("baseWishId"), "baseWishId");

        CreateOutcome outcome = txTemplate.execute(status -> {
            // PG advisory lock 串行化同一员工建版本与防双击窗口判定
            repository.advisoryLock("dev-plan-create:" + employeeId);

            if (finalIdemKey != null) {
                PlanInfo existing = repository.findPlanByIdempotencyKey(companyId, employeeId, finalIdemKey);
                if (existing != null) {
                    return reusedSummary(existing);
                }
            }

            LocalDate today = LocalDate.now();
            WishInfo latestWish = repository.findLatestWish(companyId, employeeId);
            WishInfo validWish = DevEvidenceGate.isWishValid(latestWish, today) ? latestWish : null;

            WishInfo explicitWish = null;
            Long planWishId;
            if (reqWishId != null) {
                explicitWish = repository.findWishById(companyId, reqWishId);
                if (explicitWish == null || explicitWish.employeeId() != employeeId
                        || "WITHDRAWN".equals(explicitWish.status())) {
                    throw new BizException(TalentErrorCode.DEV_WISH_INVALID, "指定基础意愿版本不存在、已撤回或不属于该员工");
                }
                planWishId = explicitWish.id();
            } else {
                planWishId = validWish != null ? validWish.id() : null;
            }

            Long targetPositionId;
            if (reqTargetPositionId != null) {
                PositionInfo tp = repository.findPosition(companyId, reqTargetPositionId);
                if (tp == null) {
                    throw new BizException(CommonErrorCode.PARAM_INVALID, "目标岗位 targetPositionId 不存在或不属于本企业");
                }
                targetPositionId = reqTargetPositionId;
            } else if (explicitWish != null && explicitWish.targetPositionId() != null) {
                targetPositionId = explicitWish.targetPositionId();
            } else if (validWish != null && validWish.targetPositionId() != null) {
                targetPositionId = validWish.targetPositionId();
            } else {
                targetPositionId = emp.positionId();
            }

            // 无显式幂等键时的 3 秒防双击复用（同员工、同目标岗位、同基础意愿的 GENERATING 任务）
            if (finalIdemKey == null) {
                PlanInfo recent = repository.findRecentGeneratingPlan(
                        companyId, employeeId, targetPositionId, planWishId, 3);
                if (recent != null) {
                    return reusedSummary(recent);
                }
            }

            KbPackageInfo kbPackage = repository.findLockedKbPackage(companyId);
            if (kbPackage == null) {
                throw new BizException(TalentErrorCode.TALENT_KB_PUBLISH_INVALID, "缺少已发布的知识包，无法锁定发展建议知识版本");
            }
            RuleConfigInfo ruleConfig = repository.findActiveDevGateRule(companyId);
            if (ruleConfig == null || ruleConfig.id() == null) {
                throw new BizException(TalentErrorCode.TALENT_RULE_CONFIG_MISSING, "缺少已发布的 DEV_GATE 规则配置");
            }
            Thresholds thresholds = Thresholds.fromRuleConfig(ruleConfig);
            GateResult gate = evidenceGate.evaluate(companyId, emp, targetPositionId, kbPackage, thresholds);

            List<Map<String, Object>> candidateMeasures = buildCandidateMeasures(
                    companyId, kbPackage.id(), gate.targetPosition(), gate.competencyRequirements());

            Map<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("snapshotAt", OffsetDateTime.now().toString());
            snapshot.put("companyId", companyId);
            snapshot.put("employeeId", employeeId);
            snapshot.put("employeeNo", emp.employeeNo());
            snapshot.put("displayName", emp.displayName());

            Map<String, Object> empSnapshot = new LinkedHashMap<>();
            empSnapshot.put("positionId", emp.positionId());
            empSnapshot.put("positionName", emp.positionName());
            empSnapshot.put("jobFamily", emp.jobFamily());
            empSnapshot.put("jobLevel", emp.jobLevel());
            empSnapshot.put("orgId", emp.orgId());
            empSnapshot.put("orgName", emp.orgName());
            snapshot.put("employee", empSnapshot);
            snapshot.put("targetPositionId", targetPositionId);
            snapshot.put("targetPosition", DevDtoMapper.positionMap(gate.targetPosition()));
            snapshot.put("kbPackageId", kbPackage.id());
            snapshot.put("kbPackageVersionNo", kbPackage.versionNo());
            snapshot.put("ruleConfigId", ruleConfig.id());
            snapshot.put("ruleConfigVersionNo", ruleConfig.versionNo());
            snapshot.put("wishId", planWishId);

            List<String> allowedRefIds = new ArrayList<>();
            Map<String, String> evidenceLabels = new LinkedHashMap<>();

            List<Map<String, Object>> evalSnapshots = new ArrayList<>();
            for (EvalInfo e : gate.officialEvaluations()) {
                String refId = "EVAL:" + e.id();
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("refId", refId);
                m.put("evalId", e.id());
                m.put("id", e.id());
                m.put("periodLabel", e.periodLabel());
                m.put("performanceRating", e.performanceRating());
                m.put("potentialLevel", e.potentialLevel());
                m.put("successorReadiness", e.successorReadiness());
                m.put("approvedAt", DevJson.iso(e.approvedAt()));
                m.put("batchId", e.batchId());
                m.put("batchRevision", e.batchRevision());
                evalSnapshots.add(m);
                allowedRefIds.add(refId);
                evidenceLabels.put(refId, (e.periodLabel() == null ? "" : e.periodLabel() + " ") + "正式评价");
            }
            snapshot.put("officialEvaluations", evalSnapshots);

            List<Map<String, Object>> projectSnapshots = new ArrayList<>();
            var sources = repository.approvedProjectSources(ctx.companyId(), employeeId);
            for (ProjectInfo p : gate.verifiedProjects()) {
                String refId = "PROJECT:" + p.id();
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("refId", refId);
                m.put("projectId", p.id());
                m.put("id", p.id());
                m.put("projectCode", p.projectCode());
                m.put("projectName", p.projectName());
                m.put("projectType", p.projectType());
                m.put("roleInProject", p.roleInProject());
                m.put("outcomeSummary", p.outcomeSummary());
                m.put("verificationStatus", p.verificationStatus());
                m.put("sourceType", p.sourceType());
                m.put("approvedBatchIds", sources.getOrDefault(p.id(), List.of()));
                m.put("startDate", DevJson.iso(p.startDate()));
                m.put("endDate", DevJson.iso(p.endDate()));
                projectSnapshots.add(m);
                allowedRefIds.add(refId);
                evidenceLabels.put(refId, p.projectName() != null ? p.projectName() : refId);
            }
            snapshot.put("projects", projectSnapshots);

            WishInfo snapshotWish = gate.currentValidWish();
            if (snapshotWish != null) {
                String refId = "WISH:" + snapshotWish.id();
                Map<String, Object> wm = new LinkedHashMap<>();
                wm.put("refId", refId);
                wm.put("wishId", snapshotWish.id());
                wm.put("id", snapshotWish.id());
                wm.put("targetPositionId", snapshotWish.targetPositionId());
                wm.put("targetDirection", snapshotWish.targetDirection());
                wm.put("rotationScope", snapshotWish.rotationScope());
                wm.put("preferredActions", snapshotWish.preferredActions() == null
                        ? List.of() : snapshotWish.preferredActions());
                wm.put("careerInterestText", snapshotWish.careerInterestText());
                wm.put("concernsText", snapshotWish.concernsText());
                wm.put("validUntil", DevJson.iso(snapshotWish.validUntil()));
                wm.put("sourceType", snapshotWish.sourceType());
                snapshot.put("wish", wm);
                allowedRefIds.add(refId);
                evidenceLabels.put(refId, "本人发展意愿");
            } else {
                snapshot.put("wish", null);
            }

            List<Map<String, Object>> compSnapshots = new ArrayList<>();
            for (CompetencyInfo c : gate.competencyRequirements()) {
                String refId = "COMPETENCY:" + c.itemCode();
                Map<String, Object> cm = new LinkedHashMap<>();
                cm.put("refId", refId);
                cm.put("itemCode", c.itemCode());
                cm.put("title", c.title());
                cm.put("dimensionCode", c.dimensionCode());
                cm.put("content", c.content());
                compSnapshots.add(cm);
                if (!allowedRefIds.contains(refId)) {
                    allowedRefIds.add(refId);
                }
                evidenceLabels.put(refId, c.title() != null ? c.title() : refId);
            }
            snapshot.put("competencyRequirements", compSnapshots);
            snapshot.put("candidateMeasures", candidateMeasures);
            snapshot.put("allowedRefIds", new ArrayList<>(new LinkedHashSet<>(allowedRefIds)));
            snapshot.put("evidenceLabels", evidenceLabels);
            snapshot.put("evidenceAssessment", gate.toAssessmentMap());
            snapshot.put("ruleConfigSnapshot", thresholds.ruleSnapshotMap());
            if (finalIdemKey != null) {
                snapshot.put("idempotencyKey", finalIdemKey);
            }

            int versionNo = repository.maxPlanVersionNo(companyId, employeeId) + 1;
            String empNoPart = emp.employeeNo() == null ? String.valueOf(employeeId) : emp.employeeNo();
            empNoPart = empNoPart.substring(0, Math.min(24, empNoPart.length()));
            String planNo = "DP-" + empNoPart + "-V" + versionNo;
            String taskToken = UUID.randomUUID().toString();

            long planId = repository.insertPlan(new PlanInsert(
                    companyId, employeeId, planNo, versionNo, targetPositionId,
                    kbPackage.id(), ruleConfig.id(), planWishId,
                    gate.level(), DevJson.toJson(snapshot), DevJson.toJson(gate.missingItems()),
                    taskToken, ctx.userId()));

            Map<String, Object> beforeAfter = new LinkedHashMap<>();
            beforeAfter.put("versionNo", versionNo);
            beforeAfter.put("evidenceLevel", gate.level());
            beforeAfter.put("status", "GENERATING");
            auditService.record(companyId, ctx.userId(), "USER", "DEV_PLAN_CREATE", "DEV_PLAN",
                    String.valueOf(planId), "创建发展建议生成任务 V" + versionNo + " 证据等级=" + gate.level(), beforeAfter);

            return new CreateOutcome(planId, planNo, employeeId, versionNo,
                    "GENERATING", "PENDING", gate.level(), taskToken, false, snapshot);
        });

        if (outcome.reused()) {
            return outcome.toSummaryMap();
        }

        if (properties.isOfflineRuleMode()) {
            // 离线规则模式：事务提交后本地同步生成并走同一套内部 CAS 守卫落库，不发 Kafka
            Map<String, Object> offlinePlanResult = offlineGenerator.generate(outcome.planId(), outcome.snapshot());
            Map<String, Object> applyBody = new LinkedHashMap<>();
            applyBody.put("taskToken", outcome.taskToken());
            applyBody.put("status", "DONE");
            applyBody.put("planResult", offlinePlanResult);
            applyBody.put("guardReport", Map.of("model", offlinePlanResult.get("model")));
            Map<String, Object> applied = txTemplate.execute(st -> doApplyAiResult(outcome.planId(), applyBody));

            PlanInfo latest = repository.findPlan(companyId, outcome.planId());
            if (latest != null) {
                return DevDtoMapper.planSummary(latest);
            }
            Map<String, Object> summary = outcome.toSummaryMap();
            if (applied != null && applied.get("status") != null) {
                summary.put("status", applied.get("status"));
                summary.put("generationStatus", applied.get("generationStatus"));
            }
            return summary;
        }

        // 事务已提交（TransactionTemplate.execute 返回即已提交），afterCommit 发 Kafka
        publishDevPlanRequested(outcome.planId(), outcome.taskToken());
        return outcome.toSummaryMap();
    }

    private void publishDevPlanRequested(long planId, String taskToken) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("planId", planId);
            payload.put("taskToken", taskToken);
            eventPublisher.publish(DevConstants.DEV_PLAN_TOPIC, DevConstants.DEV_PLAN_EVENT_TYPE, payload);
        } catch (Exception ex) {
            log.warn("发送发展建议 Kafka 事件异常 planId={} err={}", planId, ex.getMessage());
        }
    }

    private static CreateOutcome reusedSummary(PlanInfo p) {
        return new CreateOutcome(p.id(), p.planNo(), p.employeeId(), p.versionNo(),
                p.status(), p.generationStatus(), p.evidenceLevel(), p.activeTaskToken(), true, null);
    }

    private List<Map<String, Object>> buildCandidateMeasures(long companyId, long kbPackageId,
                                                             PositionInfo targetPos,
                                                             List<CompetencyInfo> competencies) {
        List<MeasureInfo> raw = repository.findDevMeasureItems(companyId, kbPackageId);
        List<Map<String, Object>> all = new ArrayList<>();
        Set<String> compDims = new LinkedHashSet<>();
        if (competencies != null) {
            for (CompetencyInfo c : competencies) {
                if (c.dimensionCode() != null) {
                    compDims.add(c.dimensionCode());
                }
            }
        }
        String targetFamily = targetPos == null ? null : targetPos.jobFamily();

        List<Map<String, Object>> scored = new ArrayList<>();
        if (raw != null) {
            for (MeasureInfo m : raw) {
                Map<String, Object> map = toCandidateMeasureMap(m);
                int score = 0;
                List<String> dims = DevJson.stringList(map.get("targetDimensions"));
                for (String d : dims) {
                    if (compDims.contains(d)) {
                        score += 3;
                        break;
                    }
                }
                List<String> families = DevJson.stringList(map.get("applicableJobFamilies"));
                if (targetFamily != null && (families.contains(targetFamily) || families.isEmpty())) {
                    score += 1;
                }
                Map<String, Object> withScore = new LinkedHashMap<>(map);
                withScore.put("_score", score);
                scored.add(withScore);
            }
        }
        scored.sort(Comparator.comparingInt((Map<String, Object> m) -> (Integer) m.get("_score")).reversed());
        int limit = Math.min(scored.size(), 50);
        for (int i = 0; i < limit; i++) {
            Map<String, Object> row = new LinkedHashMap<>(scored.get(i));
            row.remove("_score");
            all.add(row);
        }
        return all;
    }

    private static Map<String, Object> toCandidateMeasureMap(MeasureInfo m) {
        Map<String, Object> st = DevJson.mapFromJson(m.structuredJson());
        if (st == null) {
            st = Map.of();
        }
        String actionType = DevJson.str(st.get("actionType"));
        if (actionType == null) {
            actionType = DevJson.str(st.get("action_type"));
        }
        if (actionType == null || !DevConstants.ACTION_TYPES.contains(actionType)) {
            actionType = inferActionType(m.title(), m.content());
        }
        List<String> targetDims = st.get("targetDimensions") != null
                ? DevJson.stringList(st.get("targetDimensions"))
                : (m.dimensionCode() != null ? List.of(m.dimensionCode()) : List.of());
        List<String> jobFamilies = st.get("applicableJobFamilies") != null
                ? DevJson.stringList(st.get("applicableJobFamilies"))
                : (m.jobFamily() != null ? List.of(m.jobFamily()) : List.of());
        List<String> prerequisites = DevJson.stringList(st.get("prerequisites"));
        String suggestedDuration = DevJson.str(st.get("suggestedDuration"));
        if (suggestedDuration == null) {
            suggestedDuration = DevJson.str(st.get("duration"));
        }
        if (suggestedDuration == null) {
            suggestedDuration = DevJson.str(st.get("durationHint"));
        }
        if (suggestedDuration == null) {
            suggestedDuration = "4周";
        }
        String reviewCadence = DevJson.str(st.get("reviewCadence"));
        if (reviewCadence == null) {
            reviewCadence = DevJson.str(st.get("reviewMilestone"));
        }
        if (reviewCadence == null) {
            reviewCadence = "双周复盘";
        }

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("measureId", m.itemCode());
        map.put("actionType", actionType);
        map.put("title", m.title());
        map.put("content", m.content());
        map.put("targetDimensions", targetDims);
        map.put("applicableJobFamilies", jobFamilies);
        map.put("prerequisites", prerequisites);
        map.put("suggestedDuration", suggestedDuration);
        map.put("reviewCadence", reviewCadence);
        if (st.get("expectedOutcome") != null) {
            map.put("expectedOutcome", st.get("expectedOutcome"));
        }
        map.put("jobFamily", m.jobFamily());
        return map;
    }

    private static String inferActionType(String title, String content) {
        String text = (title == null ? "" : title) + " " + (content == null ? "" : content);
        if (text.contains("轮岗")) {
            return "ROTATION";
        }
        if (text.contains("导师") || text.contains("辅导") || text.contains("教练")) {
            return "MENTORING";
        }
        if (text.contains("项目历练") || text.contains("攻坚") || text.contains("挂职")) {
            return "PROJECT_STRETCH";
        }
        return "TRAINING";
    }

    // ================================================================== 2. 内部 ai-input

    public Map<String, Object> getAiInput(long planId) {
        PlanInfo plan = repository.findPlanById(planId);
        if (plan == null) {
            throw new BizException(TalentErrorCode.DEV_PLAN_NOT_FOUND);
        }
        Map<String, Object> snapshot = DevJson.mapFromJsonOrEmpty(plan.evidenceSnapshotJson());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("traceId", TraceContext.currentOrCreate());
        data.put("planId", plan.id());
        data.put("employeeRef", plan.employeeNo() != null ? plan.employeeNo() : snapshot.get("employeeNo"));

        Map<String, Object> empSnap = DevJson.asMap(snapshot.get("employee"));
        Map<String, Object> currentJob = new LinkedHashMap<>();
        currentJob.put("jobFamily", empSnap != null && empSnap.get("jobFamily") != null
                ? empSnap.get("jobFamily") : plan.currentJobFamily());
        currentJob.put("jobLevel", empSnap != null && empSnap.get("jobLevel") != null
                ? empSnap.get("jobLevel") : plan.currentJobLevel());
        currentJob.put("positionName", empSnap != null && empSnap.get("positionName") != null
                ? empSnap.get("positionName") : plan.currentPositionName());
        data.put("currentJob", currentJob);

        Map<String, Object> targetSnap = DevJson.asMap(snapshot.get("targetPosition"));
        Map<String, Object> targetPosition = new LinkedHashMap<>();
        targetPosition.put("positionId", plan.targetPositionId() != null ? plan.targetPositionId()
                : (targetSnap != null ? targetSnap.get("positionId") : null));
        targetPosition.put("positionName", plan.targetPositionName() != null ? plan.targetPositionName()
                : (targetSnap != null ? targetSnap.get("positionName") : null));
        targetPosition.put("jobFamily", targetSnap != null ? targetSnap.get("jobFamily") : currentJob.get("jobFamily"));
        data.put("targetPosition", targetPosition);

        // officialEvaluations（带 refId EVAL:<id>）
        List<Map<String, Object>> evalsOut = new ArrayList<>();
        List<Object> evalRaw = DevJson.asList(snapshot.get("officialEvaluations"));
        if (evalRaw != null) {
            for (Object eo : evalRaw) {
                Map<String, Object> e = DevJson.asMap(eo);
                if (e == null) {
                    continue;
                }
                Long evalId = safeLong(e.get("evalId") != null ? e.get("evalId") : e.get("id"));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("refId", DevJson.str(e.get("refId")) != null ? e.get("refId")
                        : (evalId != null ? "EVAL:" + evalId : null));
                item.put("evalId", evalId);
                item.put("periodLabel", e.get("periodLabel"));
                item.put("performanceRating", e.get("performanceRating"));
                item.put("potentialLevel", e.get("potentialLevel"));
                item.put("successorReadiness", e.get("successorReadiness"));
                evalsOut.add(item);
            }
        } else {
            List<EvalInfo> rows = repository.findRecentOfficialEvaluations(plan.companyId(), plan.employeeId(), 3);
            for (EvalInfo e : rows) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("refId", "EVAL:" + e.id());
                item.put("evalId", e.id());
                item.put("periodLabel", e.periodLabel());
                item.put("performanceRating", e.performanceRating());
                item.put("potentialLevel", e.potentialLevel());
                item.put("successorReadiness", e.successorReadiness());
                evalsOut.add(item);
            }
        }
        data.put("officialEvaluations", evalsOut);

        // projects（带 refId PROJECT:<id>）
        List<Map<String, Object>> projectsOut = new ArrayList<>();
        List<Object> projRaw = DevJson.asList(snapshot.get("projects"));
        if (projRaw != null) {
            for (Object po : projRaw) {
                Map<String, Object> p = DevJson.asMap(po);
                if (p == null) {
                    continue;
                }
                Long projectId = safeLong(p.get("projectId") != null ? p.get("projectId") : p.get("id"));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("refId", DevJson.str(p.get("refId")) != null ? p.get("refId")
                        : (projectId != null ? "PROJECT:" + projectId : null));
                item.put("projectId", projectId);
                item.put("projectCode", p.get("projectCode"));
                item.put("projectName", p.get("projectName"));
                item.put("roleInProject", p.get("roleInProject"));
                item.put("outcomeSummary", p.get("outcomeSummary"));
                projectsOut.add(item);
            }
        } else {
            List<ProjectInfo> rows = repository.findVerifiedProjects(plan.companyId(), plan.employeeId());
            for (ProjectInfo p : rows) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("refId", "PROJECT:" + p.id());
                item.put("projectId", p.id());
                item.put("projectCode", p.projectCode());
                item.put("projectName", p.projectName());
                item.put("roleInProject", p.roleInProject());
                item.put("outcomeSummary", p.outcomeSummary());
                projectsOut.add(item);
            }
        }
        data.put("projects", projectsOut);

        // wish（带 refId WISH:<id>，无有效意愿则为 null）
        Map<String, Object> wishSnap = DevJson.asMap(snapshot.get("wish"));
        if (wishSnap != null) {
            Long wishId = safeLong(wishSnap.get("wishId") != null ? wishSnap.get("wishId") : wishSnap.get("id"));
            Map<String, Object> w = new LinkedHashMap<>();
            w.put("refId", DevJson.str(wishSnap.get("refId")) != null ? wishSnap.get("refId")
                    : (wishId != null ? "WISH:" + wishId : null));
            w.put("wishId", wishId);
            w.put("targetDirection", wishSnap.get("targetDirection"));
            w.put("rotationScope", wishSnap.get("rotationScope"));
            w.put("preferredActions", wishSnap.get("preferredActions") == null ? List.of() : wishSnap.get("preferredActions"));
            w.put("careerInterestText", wishSnap.get("careerInterestText"));
            w.put("concernsText", wishSnap.get("concernsText"));
            data.put("wish", w);
        } else {
            data.put("wish", null);
        }

        // competencyRequirements（带 refId COMPETENCY:<itemCode>）
        List<Map<String, Object>> compOut = new ArrayList<>();
        List<Object> compRaw = DevJson.asList(snapshot.get("competencyRequirements"));
        if (compRaw != null) {
            for (Object co : compRaw) {
                Map<String, Object> c = DevJson.asMap(co);
                if (c == null) {
                    continue;
                }
                String itemCode = DevJson.str(c.get("itemCode"));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("refId", DevJson.str(c.get("refId")) != null ? c.get("refId")
                        : (itemCode != null ? "COMPETENCY:" + itemCode : null));
                item.put("itemCode", itemCode);
                item.put("title", c.get("title"));
                item.put("dimensionCode", c.get("dimensionCode"));
                item.put("content", c.get("content"));
                compOut.add(item);
            }
        } else {
            compOut = List.of();
        }
        data.put("competencyRequirements", compOut);

        List<Map<String, Object>> candidateMeasuresOut = new ArrayList<>();
        List<Object> candidateRaw = DevJson.asList(snapshot.get("candidateMeasures"));
        if (candidateRaw != null) {
            for (Object co : candidateRaw) {
                Map<String, Object> cm = DevJson.asMap(co);
                if (cm == null) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("measureId", cm.get("measureId"));
                item.put("actionType", cm.get("actionType"));
                item.put("title", cm.get("title"));
                item.put("content", cm.get("content"));
                item.put("targetDimensions", cm.get("targetDimensions") == null ? List.of() : cm.get("targetDimensions"));
                item.put("applicableJobFamilies", cm.get("applicableJobFamilies") == null ? List.of() : cm.get("applicableJobFamilies"));
                item.put("prerequisites", cm.get("prerequisites") == null ? List.of() : cm.get("prerequisites"));
                item.put("suggestedDuration", cm.get("suggestedDuration"));
                item.put("reviewCadence", cm.get("reviewCadence"));
                candidateMeasuresOut.add(item);
            }
        }
        data.put("candidateMeasures", candidateMeasuresOut);

        Map<String, Object> assessment = DevJson.asMap(snapshot.get("evidenceAssessment"));
        if (assessment == null) {
            assessment = new LinkedHashMap<>();
            assessment.put("level", plan.evidenceLevel());
            assessment.put("checks", Map.of());
            List<Object> missing = DevJson.listFromJson(plan.missingEvidenceJson());
            assessment.put("missingItems", missing == null ? List.of() : missing);
        }
        data.put("evidenceAssessment", assessment);

        Map<String, Object> ruleSnapshot = DevJson.asMap(snapshot.get("ruleConfigSnapshot"));
        if (ruleSnapshot == null) {
            RuleConfigInfo rc = repository.findRuleConfigById(plan.companyId(), plan.ruleConfigId());
            ruleSnapshot = Thresholds.fromRuleConfig(rc).ruleSnapshotMap();
        }
        if (ruleSnapshot.get("forbiddenLabelPhrases") == null) {
            ruleSnapshot.put("forbiddenLabelPhrases", DevConstants.DEFAULT_FORBIDDEN_PHRASES);
        }
        data.put("ruleConfigSnapshot", ruleSnapshot);
        return data;
    }

    // ================================================================== 3. 内部 ai-result 回写

    public Map<String, Object> applyAiResult(long planId, Map<String, Object> body) {
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        return txTemplate.execute(st -> doApplyAiResult(planId, safeBody));
    }

    private Map<String, Object> doApplyAiResult(long planId, Map<String, Object> body) {
        PlanInfo plan = repository.findPlanById(planId);
        if (plan == null) {
            throw new BizException(TalentErrorCode.DEV_PLAN_NOT_FOUND);
        }
        String taskToken = DevJson.str(body.get("taskToken"));
        String reqStatus = DevJson.str(body.get("status"));

        if (taskToken == null || !taskToken.equals(plan.activeTaskToken())
                || !"GENERATING".equals(plan.status())) {
            return appliedFalseMap(plan.id(), plan.status());
        }

        boolean isFailed = "FAILED".equalsIgnoreCase(reqStatus);
        boolean isDone = "DONE".equalsIgnoreCase(reqStatus);
        if (!isFailed && !isDone) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "回调 status 必须为 DONE 或 FAILED");
        }

        if (isFailed) {
            return applyFailedInternal(plan, taskToken, body, null);
        }

        Map<String, Object> planResult = DevJson.asMap(body.get("planResult"));
        if (planResult == null) {
            return applyFailedInternal(plan, taskToken, body, "AI 回调 DONE 但缺少合法 planResult 对象");
        }

        String outcomeType = DevJson.str(planResult.get("outcomeType"));
        String model = DevJson.str(planResult.get("model")) != null
                ? DevJson.str(planResult.get("model")) : DevJson.str(body.get("model"));
        String promptVersion = DevJson.str(planResult.get("promptVersion")) != null
                ? DevJson.str(planResult.get("promptVersion")) : DevJson.str(body.get("promptVersion"));
        Map<String, Object> snapshot = DevJson.mapFromJsonOrEmpty(plan.evidenceSnapshotJson());

        String overallLevel = effectiveEvidence(plan, snapshot);
        boolean requiresGuide = "INSUFFICIENT".equals(overallLevel);
        boolean replaceDraft = requiresGuide && !"NEED_MORE_EVIDENCE".equals(outcomeType);
        if (requiresGuide || "NEED_MORE_EVIDENCE".equals(outcomeType)) {
            List<Object> missingEvidence = DevJson.asList(planResult.get("missingEvidence"));
            if (replaceDraft || missingEvidence == null || missingEvidence.isEmpty()) {
                missingEvidence = fallbackMissingItems(snapshot, plan);
            }

            List<Object> discussionGuide = DevJson.asList(planResult.get("discussionGuide"));
            List<?> guideToStore = !replaceDraft && discussionGuide != null && !discussionGuide.isEmpty()
                    ? discussionGuide : DevOfflineGenerator.buildDiscussionGuide(missingEvidence);
            String guideJson = DevJson.toJson(guideToStore);

            Map<String, Object> guardOut = mergeBaseGuardReport(body, planResult);
            guardOut.put("javaGuardApplied", true);
            if (replaceDraft) guardOut.put("evidenceGateOverride", true);
            if (model != null) {
                guardOut.put("model", model);
            }
            if (promptVersion != null) {
                guardOut.put("promptVersion", promptVersion);
            }

            String emptyStagesDraft = DevJson.toJson(Map.of("stages", List.of()));
            boolean ok = repository.casCompletePlan(plan.id(), taskToken, new PlanCompletionUpdate(
                    "NEED_MORE_EVIDENCE", "DONE", DevJson.toJson(missingEvidence),
                    emptyStagesDraft, emptyStagesDraft, guideJson, DevJson.toJson(guardOut)));
            if (!ok) {
                return appliedFalseMap(plan.id(), "CONCURRENT_COMPLETED");
            }

            repository.insertRevision(plan.companyId(), plan.id(), 1, null,
                    "AI 补充材料访谈提纲（证据不足，model=" + (model == null ? "unknown" : model) + "）",
                    emptyStagesDraft, DevJson.toJson(DevActionGuard.emptyDiffSummary()));
            auditService.record(plan.companyId(), null, "SYSTEM", "DEV_PLAN_NEED_MORE_EVIDENCE", "DEV_PLAN",
                    String.valueOf(plan.id()), "发展建议证据不足，落补充材料清单与访谈提纲", null);

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("applied", true);
            resp.put("id", plan.id());
            resp.put("status", "NEED_MORE_EVIDENCE");
            resp.put("generationStatus", "DONE");
            return resp;
        }

        if (!"DRAFT".equals(outcomeType)) {
            return applyFailedInternal(plan, taskToken, body, "发展建议回调结果类型无效");
        }
        // DRAFT 分支：Java 二次守卫过滤
        List<Map<String, Object>> candidateMeasures = mapList(snapshot.get("candidateMeasures"));
        List<String> allowedRefIds = FrozenEvidence.of(plan).ids();
        Map<String, String> refLabels = toStringMap(snapshot.get("evidenceLabels"));

        Map<String, Object> ruleSnapshot = DevJson.asMap(snapshot.get("ruleConfigSnapshot"));
        List<String> forbiddenPhrases = ruleSnapshot != null
                ? DevJson.stringList(ruleSnapshot.get("forbiddenLabelPhrases")) : List.of();
        if (forbiddenPhrases.isEmpty()) {
            forbiddenPhrases = DevConstants.DEFAULT_FORBIDDEN_PHRASES;
        }

        Map<String, Object> wishSnap = DevJson.asMap(snapshot.get("wish"));
        String rotationScope = wishSnap != null ? DevJson.str(wishSnap.get("rotationScope")) : null;
        GuardOutcome outcome = actionGuard.guardAiStages(
                planResult.get("stages"), candidateMeasures, allowedRefIds, forbiddenPhrases,
                rotationScope, overallLevel, plan.id(), refLabels);

        Map<String, Object> guardOut = mergeBaseGuardReport(body, planResult);
        int priorDropped = extractCount(guardOut.get("droppedItems"));
        guardOut.put("droppedItems", priorDropped + outcome.droppedItems());
        guardOut.put("javaDroppedItems", outcome.droppedItems());
        guardOut.put("totalItems", Math.max(priorDropped, guardOut.get("totalItems") instanceof Number n ? n.intValue() : 0)
                + outcome.totalItems());
        guardOut.put("javaGuardApplied", true);
        guardOut.put("javaGuard", Map.of(
                "checkedItems", outcome.totalItems(),
                "droppedItems", outcome.droppedItems(),
                "droppedDetails", outcome.droppedDetails()));
        List<String> mergedWarnings = new ArrayList<>(DevJson.stringList(guardOut.get("warnings")));
        for (String w : outcome.warnings()) {
            if (!mergedWarnings.contains(w) && mergedWarnings.size() < 50) {
                mergedWarnings.add(w);
            }
        }
        guardOut.put("warnings", mergedWarnings);
        guardOut.putIfAbsent("retryCount", 0);
        guardOut.putIfAbsent("visitedNodes", List.of("java_second_guard"));
        if (model != null) {
            guardOut.put("model", model);
        }
        if (promptVersion != null) {
            guardOut.put("promptVersion", promptVersion);
        }

        Map<String, Object> draftObj = new LinkedHashMap<>();
        draftObj.put("outcomeType", "DRAFT");
        draftObj.put("stages", outcome.validStages());
        if (model != null) {
            draftObj.put("model", model);
        }

        List<Object> missingEvidence = DevJson.asList(planResult.get("missingEvidence"));
        if (missingEvidence == null || "PARTIAL".equals(overallLevel)) {
            missingEvidence = fallbackMissingItems(snapshot, plan);
        }
        String guideJson = DevJson.asList(planResult.get("discussionGuide")) != null
                ? DevJson.toJson(planResult.get("discussionGuide")) : null;

        String draftJson = DevJson.toJson(draftObj);
        boolean ok = repository.casCompletePlan(plan.id(), taskToken, new PlanCompletionUpdate(
                "DRAFT", "DONE", DevJson.toJson(missingEvidence),
                draftJson, draftJson, guideJson, DevJson.toJson(guardOut)));
        if (!ok) {
            return appliedFalseMap(plan.id(), "CONCURRENT_COMPLETED");
        }

        repository.insertRevision(plan.companyId(), plan.id(), 1, null,
                "AI 初始建议稿" + (model != null ? "（" + model + "）" : ""),
                draftJson, DevJson.toJson(DevActionGuard.emptyDiffSummary()));
        auditService.record(plan.companyId(), null, "SYSTEM", "DEV_PLAN_AI_DRAFT_DONE", "DEV_PLAN",
                String.valueOf(plan.id()),
                "发展建议草稿生成完成，有效措施 " + countActions(draftObj) + " 条，守卫剔除 " + outcome.droppedItems() + " 条",
                null);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("applied", true);
        resp.put("id", plan.id());
        resp.put("status", "DRAFT");
        resp.put("generationStatus", "DONE");
        resp.put("droppedItems", outcome.droppedItems());
        return resp;
    }

    private Map<String, Object> applyFailedInternal(PlanInfo plan, String taskToken,
                                                   Map<String, Object> body, String overrideMessage) {
        String errorMessage = overrideMessage != null ? overrideMessage : DevJson.str(body.get("errorMessage"));
        if (errorMessage == null) {
            errorMessage = "AI 发展建议生成失败";
        }
        if (errorMessage.length() > 500) {
            errorMessage = errorMessage.substring(0, 500);
        }
        Map<String, Object> guardOut = DevJson.asMap(body.get("guardReport"));
        guardOut = guardOut == null ? new LinkedHashMap<>() : new LinkedHashMap<>(guardOut);
        guardOut.put("status", "FAILED");
        guardOut.put("errorMessage", errorMessage);

        String missingJson = plan.missingEvidenceJson() == null ? "[]" : plan.missingEvidenceJson();
        boolean ok = repository.casCompletePlan(plan.id(), taskToken, new PlanCompletionUpdate(
                "GENERATE_FAILED", "FAILED", missingJson, null, null, null, DevJson.toJson(guardOut)));
        if (!ok) {
            return appliedFalseMap(plan.id(), "CONCURRENT_COMPLETED");
        }
        auditService.record(plan.companyId(), null, "SYSTEM", "DEV_PLAN_GENERATE_FAILED", "DEV_PLAN",
                String.valueOf(plan.id()), "发展建议生成失败，状态置 GENERATE_FAILED", null);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("applied", true);
        resp.put("id", plan.id());
        resp.put("status", "GENERATE_FAILED");
        resp.put("generationStatus", "FAILED");
        return resp;
    }

    private static Map<String, Object> mergeBaseGuardReport(Map<String, Object> body,
                                                           Map<String, Object> planResult) {
        Map<String, Object> outer = DevJson.asMap(body.get("guardReport"));
        Map<String, Object> inner = DevJson.asMap(planResult.get("guardReport"));
        Map<String, Object> merged = new LinkedHashMap<>();
        if (inner != null) {
            merged.putAll(inner);
        }
        if (outer != null) {
            for (Map.Entry<String, Object> e : outer.entrySet()) {
                if (!"droppedItems".equals(e.getKey())) {
                    merged.put(e.getKey(), e.getValue());
                } else if (merged.get("droppedItems") == null) {
                    merged.put("droppedItems", e.getValue());
                }
            }
        }
        return merged;
    }

    private static int extractCount(Object v) {
        if (v instanceof Number n) {
            return Math.max(0, n.intValue());
        }
        if (v instanceof List<?> l) {
            return l.size();
        }
        return 0;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> toStringMap(Object o) {
        Map<String, Object> m = DevJson.asMap(o);
        Map<String, String> out = new LinkedHashMap<>();
        if (m != null) {
            for (Map.Entry<String, Object> e : m.entrySet()) {
                if (e.getValue() != null) {
                    out.put(e.getKey(), String.valueOf(e.getValue()));
                }
            }
        }
        return out;
    }

    private static List<Map<String, Object>> mapList(Object o) {
        List<Object> list = DevJson.asList(o);
        List<Map<String, Object>> out = new ArrayList<>();
        if (list != null) {
            for (Object item : list) {
                Map<String, Object> m = DevJson.asMap(item);
                if (m != null) {
                    out.add(m);
                }
            }
        }
        return out;
    }



    private static List<Object> fallbackMissingItems(Map<String, Object> snapshot, PlanInfo plan) {
        Map<String, Object> assessment = DevJson.asMap(snapshot.get("evidenceAssessment"));
        if (assessment != null) {
            List<Object> m = DevJson.asList(assessment.get("missingItems"));
            if (m != null && !m.isEmpty()) {
                return m;
            }
        }
        List<Object> fromPlan = DevJson.listFromJson(plan.missingEvidenceJson());
        return fromPlan == null ? List.of() : fromPlan;
    }

    private static Map<String, Object> appliedFalseMap(long planId, String reasonOrStatus) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("applied", false);
        m.put("id", planId);
        m.put("reason", "STALE_OR_STATUS_MISMATCH");
        m.put("detail", reasonOrStatus);
        return m;
    }

    // ================================================================== 4. 计划查询与本人共享视图

    public PageResult<Map<String, Object>> listPlans(Long employeeId, String status, int page, int pageSize) {
        int safePage = PageResult.clampPage(page);
        int safeSize = PageResult.clampPageSize(pageSize, 20);

        TalentContext viewCtx = DevAccessSupport.tryRequire(guard, TalentPermissionCatalog.DEV_VIEW);
        if (viewCtx != null) {
            PlanQuery q = new PlanQuery(viewCtx.companyId(), viewCtx.allCompanyScope(), viewCtx.orgIds(),
                    employeeId, false, status, safeSize, (safePage - 1) * safeSize);
            long total = repository.countPlans(q);
            if (total == 0) {
                return PageResult.of(0, safePage, safeSize, List.of());
            }
            List<PlanInfo> rows = repository.listPlans(q);
            List<Map<String, Object>> items = new ArrayList<>();
            for (PlanInfo p : rows) {
                items.add(DevDtoMapper.planSummary(p));
            }
            return PageResult.of(total, safePage, safeSize, items);
        }

        // 无 dev:view：仅允许本人查询本人已共享定稿计划
        long selfEmployeeId = guard.requireSelfEmployee();
        TalentContext selfCtx = guard.require(TalentPermissionCatalog.DEV_WISH_SELF);
        if (employeeId != null && employeeId != selfEmployeeId) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "只能查询本人的共享发展建议");
        }
        String safeStatus = null;
        if (status != null && !status.isBlank()) {
            if (!SHARED_STATUSES.contains(status.trim())) {
                return PageResult.of(0, safePage, safeSize, List.of());
            }
            safeStatus = status.trim();
        }
        PlanQuery q = new PlanQuery(selfCtx.companyId(), true, List.of(),
                selfEmployeeId, true, safeStatus, safeSize, (safePage - 1) * safeSize);
        long total = repository.countPlans(q);
        if (total == 0) {
            return PageResult.of(0, safePage, safeSize, List.of());
        }
        List<PlanInfo> rows = repository.listPlans(q);
        List<Map<String, Object>> items = new ArrayList<>();
        for (PlanInfo p : rows) {
            if (p.sharedWithEmployee() && SHARED_STATUSES.contains(p.status())) {
                items.add(DevDtoMapper.planSummary(p));
            }
        }
        return PageResult.of(total, safePage, safeSize, items);
    }

    public Object getPlanView(long planId) {
        TalentContext base = guard.currentContext();
        long companyId = base.companyId();
        PlanInfo plan = repository.findPlan(companyId, planId);
        if (plan == null) {
            throw new BizException(TalentErrorCode.DEV_PLAN_NOT_FOUND);
        }

        TalentContext viewCtx = DevAccessSupport.tryRequire(guard, TalentPermissionCatalog.DEV_VIEW);
        if (viewCtx != null && viewCtx.canAccessOrg(plan.employeeOrgId())) {
            List<RevisionInfo> revisions = repository.findRevisions(plan.id());
            List<CommInfo> comms = repository.findCommunicationsByPlan(plan.id());
            Map<String, Object> detail = DevDtoMapper.managerPlanDetail(plan, revisions, comms);
            Object model = ((Map<?, ?>) detail.get("guardReport")) != null
                    ? ((Map<?, ?>) detail.get("guardReport")).get("model") : null;
            detail.put("model", model);
            return detail;
        }

        boolean isSelf = base.employeeId() != null && base.employeeId().equals(plan.employeeId());
        if (isSelf) {
            if (!isSharedVisibleToEmployee(plan)) {
                throw new BizException(TalentErrorCode.DEV_PLAN_NOT_SHARED);
            }
            return DevDtoMapper.toSharedPlanView(plan, repository.findCommunicationsByPlan(plan.id()));
        }

        throw new BizException(CommonErrorCode.FORBIDDEN, "无权查看该发展建议");
    }

    public List<EmployeeSharedPlanView> listMySharedPlans() {
        long employeeId = guard.requireSelfEmployee();
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_WISH_SELF);
        long companyId = ctx.companyId();

        List<PlanInfo> all = repository.findSharedPlansForEmployee(companyId, employeeId);
        List<PlanInfo> visible = new ArrayList<>();
        List<Long> ids = new ArrayList<>();
        if (all != null) {
            for (PlanInfo p : all) {
                if (isSharedVisibleToEmployee(p)) {
                    visible.add(p);
                    ids.add(p.id());
                }
            }
        }
        Map<Long, List<CommInfo>> commMap = ids.isEmpty()
                ? Map.of() : repository.findCommunicationsByPlanIds(ids);
        if (commMap == null) {
            commMap = Map.of();
        }

        List<EmployeeSharedPlanView> out = new ArrayList<>();
        for (PlanInfo p : visible) {
            out.add(DevDtoMapper.toSharedPlanView(p, commMap.get(p.id())));
        }
        return out;
    }

    private static boolean isSharedVisibleToEmployee(PlanInfo p) {
        return p.sharedWithEmployee() && SHARED_STATUSES.contains(p.status());
    }

    // ================================================================== 5. 草稿编辑

    /** 生成和人工操作使用相同的上限。旧版快照没有等级时沿用计划等级。 */
    private static String effectiveEvidence(PlanInfo plan, Map<String, Object> snapshot) {
        Map<String, Object> assessment = DevJson.asMap(snapshot.get("evidenceAssessment"));
        String frozen = assessment == null ? null : DevJson.str(assessment.get("level"));
        String level = plan.evidenceLevel();
        if (frozen == null) frozen = level;
        if ("SUFFICIENT".equals(level) && "SUFFICIENT".equals(frozen)) return "SUFFICIENT";
        if (("SUFFICIENT".equals(level) || "PARTIAL".equals(level))
                && ("SUFFICIENT".equals(frozen) || "PARTIAL".equals(frozen))) return "PARTIAL";
        return "INSUFFICIENT";
    }

    private static String requireDraftEvidence(PlanInfo plan) {
        String level = effectiveEvidence(plan, DevJson.mapFromJsonOrEmpty(plan.evidenceSnapshotJson()));
        if ("INSUFFICIENT".equals(level)) {
            throw new BizException(TalentErrorCode.DEV_PLAN_STATE_INVALID, "证据不足，请先补充证据并重新生成发展建议");
        }
        return level;
    }

    public Map<String, Object> saveDraft(long planId, Map<String, Object> rawBody) {
        Map<String, Object> body = rawBody == null ? Map.of() : rawBody;
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_DRAFT);
        PlanInfo plan = repository.findPlan(ctx.companyId(), planId);
        if (plan == null) {
            throw new BizException(TalentErrorCode.DEV_PLAN_NOT_FOUND);
        }
        DevAccessSupport.requireOrgScope(ctx, plan.employeeOrgId());

        if (!"DRAFT".equals(plan.status())) {
            throw new BizException(TalentErrorCode.DEV_PLAN_STATE_INVALID, "仅 DRAFT 状态的草稿允许编辑保存");
        }
        Long expectedVersionObj = parseOptionalLong(body.get("expectedVersion"), "expectedVersion");
        if (expectedVersionObj == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "expectedVersion 不能为空");
        }
        long expectedVersion = expectedVersionObj;
        if (expectedVersion != plan.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        Map<String, Object> rawDraft = DevJson.asMap(body.get("currentDraft"));
        if (rawDraft == null) {
            rawDraft = DevJson.asMap(body.get("draft"));
        }
        if (rawDraft == null && DevJson.asList(body.get("stages")) != null) {
            rawDraft = body;
        }
        if (rawDraft == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "currentDraft 不能为空");
        }

        String draftLevel = requireDraftEvidence(plan);
        String rotationScope = extractRotationScope(plan);
        List<String> phrases = loadForbiddenPhrases(plan);
        ManualDraftResult mr = actionGuard.normalizeManualDraft(
                rawDraft, plan.id(), phrases, rotationScope, draftLevel, FrozenEvidence.of(plan), false);

        Map<String, Object> oldDraft = DevJson.mapFromJson(plan.currentDraftJson());
        if (oldDraft == null) {
            oldDraft = DevJson.mapFromJson(plan.aiDraftJson());
        }
        Map<String, Object> diffSummary = actionGuard.computeDiff(oldDraft, mr.draftObj());
        String editNote = truncate(DevJson.str(body.get("editNote")), 500);

        Map<String, Object> result = txTemplate.execute(st -> {
            boolean ok = repository.casSaveDraft(plan.id(), expectedVersion, DevJson.toJson(mr.draftObj()));
            if (!ok) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            int newRevision = repository.maxRevisionNo(plan.id()) + 1;
            repository.insertRevision(plan.companyId(), plan.id(), newRevision, ctx.userId(),
                    editNote, DevJson.toJson(mr.draftObj()), DevJson.toJson(diffSummary));

            Map<String, Object> beforeAfter = new LinkedHashMap<>();
            beforeAfter.put("revision", newRevision);
            beforeAfter.put("version", expectedVersion + 1);
            auditService.record(plan.companyId(), ctx.userId(), "USER", "DEV_PLAN_DRAFT_SAVE", "DEV_PLAN",
                    String.valueOf(plan.id()),
                    "保存发展建议工作稿 revision=" + newRevision + "（新增 " + diffSummary.get("addedCount")
                            + " 删除 " + diffSummary.get("removedCount") + " 修改 " + diffSummary.get("modifiedCount") + "）",
                    beforeAfter);

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("id", plan.id());
            resp.put("version", expectedVersion + 1);
            resp.put("revision", newRevision);
            resp.put("diffSummary", diffSummary);
            resp.put("warnings", mr.warnings());
            resp.put("issues", mr.issues());
            return resp;
        });
        return result;
    }

    // ================================================================== 6. 确认定稿

    public Map<String, Object> confirmPlan(long planId, Map<String, Object> rawBody) {
        Map<String, Object> body = rawBody == null ? Map.of() : rawBody;
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_CONFIRM);
        PlanInfo plan = repository.findPlan(ctx.companyId(), planId);
        if (plan == null) {
            throw new BizException(TalentErrorCode.DEV_PLAN_NOT_FOUND);
        }
        DevAccessSupport.requireOrgScope(ctx, plan.employeeOrgId());

        // 严格规则：status 必须为 DRAFT（NEED_MORE_EVIDENCE 不允许直接定稿，即使传 discussionOnly 或 managerSummary）
        if (!"DRAFT".equals(plan.status())) {
            throw new BizException(TalentErrorCode.DEV_PLAN_STATE_INVALID,
                    "NEED_MORE_EVIDENCE".equals(plan.status())
                            ? "证据不足状态不能直接定稿发展建议，请先补充证据或通过沟通流水记录访谈内容"
                            : "仅 DRAFT 草稿状态允许确认定稿");
        }

        Long expectedVersionObj = parseOptionalLong(body.get("expectedVersion"), "expectedVersion");
        long expectedVersion = expectedVersionObj != null ? expectedVersionObj : plan.version();
        if (expectedVersion != plan.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        Boolean shareFlag = DevJson.toBool(body.get("shareWithEmployee"));
        if (shareFlag == null) {
            shareFlag = DevJson.toBool(body.get("sharedWithEmployee"));
        }
        final boolean sharedWithEmployee = shareFlag != null ? shareFlag : true;

        String bodyManagerSummary = DevJson.str(body.get("managerSummary"));
        if (bodyManagerSummary != null && bodyManagerSummary.length() > 2000) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "managerSummary 长度不能超过 2000 字");
        }
        String effectiveManagerSummary = bodyManagerSummary != null ? bodyManagerSummary : plan.managerSummary();

        Map<String, Object> rawDraft = DevJson.asMap(body.get("currentDraft"));
        String draftJsonToStore;
        Map<String, Object> draftObjForCheck;
        String draftLevel = requireDraftEvidence(plan);
        Map<String,Object> storedDraft = DevJson.mapFromJson(plan.currentDraftJson() != null
                ? plan.currentDraftJson() : plan.aiDraftJson());
        if (rawDraft == null && body.containsKey("currentDraft") && body.get("currentDraft") != null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "currentDraft 格式无效");
        }
        ManualDraftResult manualResult = actionGuard.normalizeManualDraft(
                rawDraft == null ? storedDraft : rawDraft, plan.id(), loadForbiddenPhrases(plan),
                extractRotationScope(plan), draftLevel, FrozenEvidence.of(plan), true);
        draftObjForCheck = manualResult.draftObj();
        // Persist checked evidence and capped levels even without edits. Automatic
        // enrichment (e.g. measureTitle) is not a new manager-authored revision.
        boolean hasNewDraft = rawDraft != null && !rawDraft.equals(storedDraft)
                && !draftObjForCheck.equals(storedDraft);
        draftJsonToStore = DevJson.toJson(draftObjForCheck);

        int actionCount = countActions(draftObjForCheck);
        if (actionCount == 0 && (effectiveManagerSummary == null || effectiveManagerSummary.isBlank())) {
            throw new BizException(TalentErrorCode.DEV_PLAN_DRAFT_EMPTY);
        }

        String editNote = truncate(DevJson.str(body.get("editNote")), 500);
        final ManualDraftResult finalManual = manualResult;

        Map<String, Object> result = txTemplate.execute(st -> {
            // 同事务先 CAS 锁定计划行（状态/版本不符抛 40004 整体回滚），再落新 revision，提交时原子生效
            boolean ok = repository.casConfirmPlan(plan.id(), expectedVersion, draftJsonToStore,
                    effectiveManagerSummary, ctx.userId(), sharedWithEmployee);
            if (!ok) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            if (hasNewDraft && finalManual != null) {
                Map<String, Object> oldDraft = DevJson.mapFromJson(plan.currentDraftJson());
                if (oldDraft == null) {
                    oldDraft = DevJson.mapFromJson(plan.aiDraftJson());
                }
                Map<String, Object> diff = actionGuard.computeDiff(oldDraft, finalManual.draftObj());
                int newRevision = repository.maxRevisionNo(plan.id()) + 1;
                repository.insertRevision(plan.companyId(), plan.id(), newRevision, ctx.userId(),
                        editNote != null ? editNote : "确认定稿前保存最终工作稿",
                        draftJsonToStore, DevJson.toJson(diff));
            }

            Map<String, Object> beforeAfter = new LinkedHashMap<>();
            beforeAfter.put("status", "CONFIRMED");
            beforeAfter.put("sharedWithEmployee", sharedWithEmployee);
            auditService.record(plan.companyId(), ctx.userId(), "USER", "DEV_PLAN_CONFIRM", "DEV_PLAN",
                    String.valueOf(plan.id()),
                    "确认发展建议定稿 V" + plan.versionNo() + " sharedWithEmployee=" + sharedWithEmployee,
                    beforeAfter);

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("id", plan.id());
            resp.put("status", "CONFIRMED");
            resp.put("version", expectedVersion + 1);
            resp.put("sharedWithEmployee", sharedWithEmployee);
            return resp;
        });
        return result;
    }

    // ================================================================== 7. 修订历史与恢复

    public Map<String, Object> getRevisions(long planId, Integer compareFrom, Integer compareTo) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_VIEW);
        PlanInfo plan = repository.findPlan(ctx.companyId(), planId);
        if (plan == null) {
            throw new BizException(TalentErrorCode.DEV_PLAN_NOT_FOUND);
        }
        DevAccessSupport.requireOrgScope(ctx, plan.employeeOrgId());

        List<RevisionInfo> revisions = repository.findRevisions(plan.id());
        List<Map<String, Object>> items = new ArrayList<>();
        if (revisions != null) {
            for (RevisionInfo r : revisions) {
                Map<String, Object> m = DevDtoMapper.revisionBrief(r);
                m.put("id", r.id());
                Map<String, Object> snap = DevJson.mapFromJson(r.draftSnapshotJson());
                m.put("draftSnapshot", snap != null ? snap : Map.of("stages", List.of()));
                items.add(m);
            }
        }

        Map<String, Object> diff = null;
        if (compareFrom != null && compareTo != null) {
            Map<String, Object> snapFrom = null;
            Map<String, Object> snapTo = null;
            if (revisions != null) {
                for (RevisionInfo r : revisions) {
                    if (r.revision() == compareFrom) {
                        snapFrom = DevJson.mapFromJson(r.draftSnapshotJson());
                    }
                    if (r.revision() == compareTo) {
                        snapTo = DevJson.mapFromJson(r.draftSnapshotJson());
                    }
                }
            }
            if (snapFrom == null || snapTo == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "compareFrom 或 compareTo 指定的修订版本不存在");
            }
            diff = actionGuard.computeDiff(snapFrom, snapTo);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("revisions", items);
        data.put("items", items);
        data.put("compareFrom", compareFrom);
        data.put("compareTo", compareTo);
        data.put("diff", diff);
        data.put("comparison", diff);
        return data;
    }

    public Map<String, Object> restoreRevision(long planId, int revision, Map<String, Object> rawBody) {
        Map<String, Object> body = rawBody == null ? Map.of() : rawBody;
        TalentContext ctx = guard.require(TalentPermissionCatalog.DEV_DRAFT);
        PlanInfo plan = repository.findPlan(ctx.companyId(), planId);
        if (plan == null) {
            throw new BizException(TalentErrorCode.DEV_PLAN_NOT_FOUND);
        }
        DevAccessSupport.requireOrgScope(ctx, plan.employeeOrgId());
        if (!"DRAFT".equals(plan.status())) {
            throw new BizException(TalentErrorCode.DEV_PLAN_STATE_INVALID, "仅 DRAFT 草稿状态支持恢复历史版本为新草稿");
        }

        Long expectedVersionObj = parseOptionalLong(body.get("expectedVersion"), "expectedVersion");
        if (expectedVersionObj == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "expectedVersion 不能为空");
        }
        long expectedVersion = expectedVersionObj;
        if (expectedVersion != plan.version()) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }

        RevisionInfo target = repository.findRevision(plan.id(), revision);
        if (target == null) {
            throw new BizException(TalentErrorCode.DEV_PLAN_NOT_FOUND, "指定修订版本不存在");
        }
        Map<String, Object> draftObj = DevJson.mapFromJson(target.draftSnapshotJson());
        if (draftObj == null) {
            draftObj = new LinkedHashMap<>();
            draftObj.put("stages", List.of());
        }
        String draftLevel = requireDraftEvidence(plan);
        ManualDraftResult restored = actionGuard.normalizeManualDraft(draftObj, plan.id(), loadForbiddenPhrases(plan),
                extractRotationScope(plan), draftLevel, FrozenEvidence.of(plan), false);
        draftObj = restored.draftObj();
        String editNote = DevJson.str(body.get("editNote"));
        if (editNote == null) {
            editNote = "恢复自第 " + revision + " 版";
        }
        editNote = truncate(editNote, 500);

        Map<String, Object> oldDraft = DevJson.mapFromJson(plan.currentDraftJson());
        Map<String, Object> diff = actionGuard.computeDiff(oldDraft, draftObj);
        String draftJson = DevJson.toJson(draftObj);
        String diffJson = DevJson.toJson(diff);
        final String finalEditNote = editNote;

        Map<String, Object> result = txTemplate.execute(st -> {
            boolean ok = repository.casSaveDraft(plan.id(), expectedVersion, draftJson);
            if (!ok) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            int newRevision = repository.maxRevisionNo(plan.id()) + 1;
            repository.insertRevision(plan.companyId(), plan.id(), newRevision, ctx.userId(),
                    finalEditNote, draftJson, diffJson);
            auditService.record(plan.companyId(), ctx.userId(), "USER", "DEV_PLAN_REVISION_RESTORE", "DEV_PLAN",
                    String.valueOf(plan.id()),
                    "恢复历史修订 V" + revision + " 为新修订 revision=" + newRevision, null);

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("id", plan.id());
            resp.put("version", expectedVersion + 1);
            resp.put("revision", newRevision);
            resp.put("restoredFrom", revision);
            resp.put("issues", restored.issues());
            resp.put("warnings", restored.warnings());
            resp.put("diffSummary", diff);
            return resp;
        });
        return result;
    }

    // ================================================================== 8. 沟通反馈

    private Map<String,Object> followUp(TalentContext base, long planId, Map<String,Object> body, String summary,
                                        String feedback, LocalDate nextDate) {
        PlanInfo plan = repository.lockPlan(base.companyId(),planId);
        if (plan == null) throw new BizException(TalentErrorCode.DEV_PLAN_NOT_FOUND);
        boolean self = base.employeeId()!=null && base.employeeId().equals(plan.employeeId());
        // A manager recording feedback on their own plan is always the employee.
        if (self) {
            if (!isSharedVisibleToEmployee(plan)) throw new BizException(TalentErrorCode.DEV_PLAN_NOT_SHARED);
            if (summary!=null || nextDate!=null || body.get("ownerRole")!=null || body.get("actionStatus")!=null
                    || body.get("reviewResult")!=null || body.get("previousManagerEventId")!=null) {
                throw new BizException(CommonErrorCode.FORBIDDEN);
            }
            if (feedback==null || feedback.isBlank() || feedback.length()>1000) throw new BizException(CommonErrorCode.PARAM_INVALID,"请填写本人反馈");
        } else {
            var ctx = guard.require(TalentPermissionCatalog.DEV_DRAFT);
            DevAccessSupport.requireOrgScope(ctx, plan.employeeOrgId());
            if (summary==null || summary.isBlank() || summary.length()>2000 || feedback!=null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID,"经理须填写沟通纪要，本人反馈由员工提交");
            }
        }
        if (!SHARED_STATUSES.contains(plan.status())) throw new BizException(TalentErrorCode.DEV_PLAN_STATE_INVALID);
        String key = DevJson.str(body.get("actionKey"));
        String eventId = DevJson.str(body.get("clientEventId"));
        if (key==null || key.length()>128 || eventId==null || !eventId.matches("[A-Za-z0-9_-]{1,80}")) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,"措施或事件标识无效");
        }
        Map<String,Object> draft = DevJson.mapFromJsonOrEmpty(plan.currentDraftJson());
        long count = mapList(draft.get("stages")).stream().flatMap(s -> mapList(s.get("actions")).stream())
                .filter(a -> key.equals(a.get("actionKey"))).count();
        if (count!=1) throw new BizException(CommonErrorCode.PARAM_INVALID,"无法在确认稿中唯一定位措施");
        int revision = repository.maxRevisionNo(planId);
        Long requested = parseOptionalLong(body.get("confirmedRevision"),"confirmedRevision");
        if (revision<1 || (!self && requested==null) || (requested!=null && requested!=revision)) {
            throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
        }
        String status = DevJson.str(body.get("actionStatus"));
        String owner = DevJson.str(body.get("ownerRole"));
        String result = DevJson.str(body.get("reviewResult"));
        Long previous = parseOptionalLong(body.get("previousManagerEventId"),"previousManagerEventId");
        FollowUp event = new FollowUp(key,revision,eventId,previous,status,owner,result);
        CommInfo last = null;
        for (var row : repository.findCommunicationsByPlan(planId)) {
            var f = row.followUp();
            if (f==null) continue;
            if (row.authorUserId()==base.userId() && eventId.equals(f.clientEventId())) {
                if (!event.equals(f) || !java.util.Objects.equals(summary,row.managerSummary())
                        || !java.util.Objects.equals(feedback,row.employeeFeedback())
                        || !java.util.Objects.equals(nextDate,row.nextReviewDate())) {
                    throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
                }
                return DevDtoMapper.commMap(row);
            }
            if (f.confirmedRevision()==revision && key.equals(f.actionKey()) && "MANAGER_RECORDED".equals(row.feedbackSource())
                    && (last==null || row.id()>last.id())) last=row;
        }
        if (!self) {
            if (!java.util.Objects.equals(previous,last==null ? null : Long.valueOf(last.id()))) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT,"进度已更新，请刷新后重试");
            }
            if (owner==null || !Set.of("MANAGER","EMPLOYEE").contains(owner) || status==null
                    || !Set.of("DONE","BLOCKED","IN_PROGRESS").contains(status) || (result!=null && result.length()>1000)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID,"请指定责任角色与处理状态，复查结果最长 1000 字");
            }
            if ("DONE".equals(status)) {
                if (result==null || nextDate!=null) throw new BizException(CommonErrorCode.PARAM_INVALID,"完成须有成果且无需下次日期");
            } else if (nextDate==null || nextDate.isBefore(LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")))) {
                throw new BizException(CommonErrorCode.PARAM_INVALID,"未完成须填写不早于今日的复盘日期，重开时在纪要中说明理由");
            }
        }
        if (pauseActionFollowUp) {
            throw new BizException(TalentErrorCode.DEV_PLAN_STATE_INVALID, "逐项沟通暂时只读，仍可使用计划级沟通");
        }
        String source = self ? DevConstants.SOURCE_EMPLOYEE_SELF : "MANAGER_RECORDED";
        long id = repository.insertCommunication(new CommInsert(plan.companyId(),planId,plan.employeeId(),source,
                base.userId(),summary,feedback,nextDate,event));
        repository.updatePlanAfterCommunication(planId,false,null,"COMMUNICATED");
        auditService.record(plan.companyId(),base.userId(),"USER","DEV_COMM_ADD","DEV_PLAN",String.valueOf(planId),
                "逐项沟通 commId="+id,Map.of("actionKey",key,"confirmedRevision",revision));
        return DevDtoMapper.commMap(new CommInfo(id,planId,plan.employeeId(),source,base.userId(),summary,feedback,
                nextDate,OffsetDateTime.now(),event));
    }

    public Map<String, Object> addCommunication(long planId, Map<String, Object> rawBody) {
        Map<String, Object> body = rawBody == null ? Map.of() : rawBody;
        TalentContext base = guard.currentContext();
        PlanInfo plan = repository.findPlan(base.companyId(), planId);
        if (plan == null) {
            throw new BizException(TalentErrorCode.DEV_PLAN_NOT_FOUND);
        }

        boolean isSelfEmployee = base.employeeId() != null && base.employeeId().equals(plan.employeeId());
        TalentContext draftCtx = DevAccessSupport.tryRequire(guard, TalentPermissionCatalog.DEV_DRAFT);
        boolean managerAllowed = draftCtx != null && draftCtx.canAccessOrg(plan.employeeOrgId());

        String managerSummary = DevJson.str(body.get("managerSummary"));
        String employeeFeedback = DevJson.str(body.get("employeeFeedback"));
        LocalDate nextReviewDate = null;
        try {
            nextReviewDate = DevJson.toDate(body.get("nextReviewDate"));
        } catch (Exception ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "nextReviewDate 日期格式不正确（yyyy-MM-dd）");
        }

        if (body.containsKey("actionKey")) {
            final LocalDate reviewDate = nextReviewDate;
            return txTemplate.execute(st -> followUp(base, planId, body, managerSummary, employeeFeedback, reviewDate));
        }
        if (List.of("clientEventId","actionStatus","confirmedRevision","previousManagerEventId","ownerRole","reviewResult")
                .stream().anyMatch(body::containsKey)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "逐项沟通须指定 actionKey");
        }
        boolean managerBranch = managerAllowed
                && (!isSelfEmployee || managerSummary != null
                        || (nextReviewDate != null && employeeFeedback == null));

        if (managerBranch) {
            if (managerSummary != null && managerSummary.length() > 2000) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "managerSummary 长度不能超过 2000 字");
            }
            if (employeeFeedback != null && employeeFeedback.length() > 1000) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "employeeFeedback 长度不能超过 1000 字");
            }
            // DB CHECK 要求 manager_summary 或 employee_feedback 至少一项非 NULL
            if (managerSummary == null && employeeFeedback == null) {
                throw new BizException(CommonErrorCode.PARAM_MISSING,
                        "请至少填写沟通纪要 managerSummary 或员工反馈 employeeFeedback 之一");
            }

            final String finalManagerSummary = managerSummary;
            final String finalEmployeeFeedback = employeeFeedback;
            final LocalDate finalNextReview = nextReviewDate;

            Map<String, Object> result = txTemplate.execute(st -> {
                long id = repository.insertCommunication(new CommInsert(
                        plan.companyId(), plan.id(), plan.employeeId(), "MANAGER_RECORDED",
                        base.userId(), finalManagerSummary, finalEmployeeFeedback, finalNextReview));
                String newStatus = SHARED_STATUSES.contains(plan.status()) ? "COMMUNICATED" : plan.status();
                repository.updatePlanAfterCommunication(plan.id(), finalManagerSummary != null,
                        finalManagerSummary, newStatus);
                auditService.record(plan.companyId(), base.userId(), "USER", "DEV_COMM_ADD", "DEV_PLAN",
                        String.valueOf(plan.id()), "管理者新增沟通记录 commId=" + id, null);
                CommInfo inserted = new CommInfo(id, plan.id(), plan.employeeId(), "MANAGER_RECORDED",
                        base.userId(), finalManagerSummary, finalEmployeeFeedback, finalNextReview,
                        OffsetDateTime.now());
                return DevDtoMapper.commMap(inserted);
            });
            return result;
        }

        // 员工本人分支（纯员工或管理者以自己身份只传 employeeFeedback）
        if (!isSelfEmployee) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "无权限为该计划填写沟通记录");
        }
        if (!isSharedVisibleToEmployee(plan)) {
            throw new BizException(TalentErrorCode.DEV_PLAN_NOT_SHARED);
        }
        if (employeeFeedback == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "员工反馈 employeeFeedback 不能为空");
        }
        if (employeeFeedback.length() > 1000) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "employeeFeedback 长度不能超过 1000 字");
        }

        final String finalFeedback = employeeFeedback;
        final LocalDate finalNextReview = nextReviewDate;
        Map<String, Object> result = txTemplate.execute(st -> {
            long id = repository.insertCommunication(new CommInsert(
                    plan.companyId(), plan.id(), plan.employeeId(), DevConstants.SOURCE_EMPLOYEE_SELF,
                    base.userId(), null, finalFeedback, finalNextReview));
            String newStatus = SHARED_STATUSES.contains(plan.status()) ? "COMMUNICATED" : plan.status();
            // 员工反馈绝不覆盖 manager_summary
            repository.updatePlanAfterCommunication(plan.id(), false, null, newStatus);
            auditService.record(plan.companyId(), base.userId(), "USER", "DEV_COMM_ADD", "DEV_PLAN",
                    String.valueOf(plan.id()), "员工本人新增发展反馈 commId=" + id, null);
            CommInfo inserted = new CommInfo(id, plan.id(), plan.employeeId(), DevConstants.SOURCE_EMPLOYEE_SELF,
                    base.userId(), null, finalFeedback, finalNextReview, OffsetDateTime.now());
            return DevDtoMapper.commMap(inserted);
        });
        return result;
    }

    // ================================================================== 9. Markdown 导出

    public byte[] exportMarkdown(long planId) {
        TalentContext base = guard.currentContext();
        PlanInfo plan = repository.findPlan(base.companyId(), planId);
        if (plan == null) {
            throw new BizException(TalentErrorCode.DEV_PLAN_NOT_FOUND);
        }

        TalentContext exportCtx = DevAccessSupport.tryRequire(guard, TalentPermissionCatalog.DEV_EXPORT);
        boolean managerExport = exportCtx != null && exportCtx.canAccessOrg(plan.employeeOrgId());
        boolean isSelf = base.employeeId() != null && base.employeeId().equals(plan.employeeId());

        if (!managerExport) {
            if (!isSelf) {
                throw new BizException(CommonErrorCode.FORBIDDEN, "无权限导出该发展建议");
            }
            if (!isSharedVisibleToEmployee(plan)) {
                throw new BizException(TalentErrorCode.DEV_PLAN_NOT_SHARED);
            }
        }

        List<CommInfo> comms = repository.findCommunicationsByPlan(plan.id());
        List<RevisionInfo> revisions = managerExport ? repository.findRevisions(plan.id()) : List.of();
        byte[] content = (managerExport ? buildMarkdown(plan, true, comms, revisions)
                : sharedMarkdown(DevDtoMapper.toSharedPlanView(plan, comms))).getBytes(StandardCharsets.UTF_8);

        auditService.record(plan.companyId(), base.userId(), "USER", "DEV_PLAN_EXPORT", "DEV_PLAN",
                String.valueOf(plan.id()), "导出发展沟通纪要 Markdown（managerView=" + managerExport + "）", null);
        return content;
    }

    private String sharedMarkdown(EmployeeSharedPlanView view) {
        StringBuilder text = new StringBuilder("# 本人发展建议\n\n");
        for (var stage : mapList(DevJson.asMap(view.currentDraft()).get("stages"))) {
            text.append("## ").append(mdSafe(stage.get("stageLabel"))).append("\n\n");
            for (var action : mapList(stage.get("actions"))) {
                text.append("- ").append(mdSafe(action.get("title"))).append("\n");
                for (String field : List.of("actionDetail","expectedOutcome","reviewMilestone")) {
                    if (DevJson.str(action.get(field)) != null) text.append("  - ").append(mdSafe(action.get(field))).append("\n");
                }
                for (var ref : mapList(action.get("evidenceRefs"))) {
                    text.append("  - 依据类别 ").append(mdSafe(ref.get("label"))).append("\n");
                }
            }
        }
        if (view.managerSummary()!=null) text.append("\n## 沟通纪要\n\n").append(mdSafe(view.managerSummary())).append("\n");
        return text.toString();
    }

    private String buildMarkdown(PlanInfo plan, boolean managerView,
                                 List<CommInfo> comms, List<RevisionInfo> revisions) {
        FrozenEvidence exportEvidence = FrozenEvidence.of(plan);
        Map<String, Object> snapshot = DevJson.mapFromJsonOrEmpty(plan.evidenceSnapshotJson());
        Map<String, Object> draft = DevJson.mapFromJson(plan.currentDraftJson());
        if (draft == null) {
            draft = DevJson.mapFromJson(plan.aiDraftJson());
        }
        List<Object> missing = DevJson.listFromJson(plan.missingEvidenceJson());
        if (missing == null) {
            missing = List.of();
        }

        StringBuilder sb = new StringBuilder();
        sb.append("# 发展沟通纪要与发展建议\n\n");
        sb.append("> 计划编号：").append(mdSafe(plan.planNo())).append(" ｜ 版本 V").append(plan.versionNo()).append("\n\n");

        sb.append("## 一、基本信息\n\n");
        sb.append("- 员工：").append(mdSafe(plan.employeeNo())).append("（").append(mdSafe(plan.displayName())).append("）\n");
        sb.append("- 当前岗位/序列/职级：").append(mdSafe(plan.currentPositionName())).append(" / ")
                .append(mdSafe(plan.currentJobFamily())).append(" / ").append(mdSafe(plan.currentJobLevel())).append("\n");
        sb.append("- 目标岗位：").append(mdSafe(plan.targetPositionName())).append("\n");
        sb.append("- 计划状态：").append(mdSafe(plan.status())).append("（生成状态 ").append(mdSafe(plan.generationStatus())).append("）\n");
        sb.append("- 证据完备度：").append(mdSafe(plan.evidenceLevel())).append("\n");
        sb.append("- 锁定知识包 ID / 版本号：").append(plan.kbPackageId()).append(" / ")
                .append(snapshot.get("kbPackageVersionNo") == null ? "—" : snapshot.get("kbPackageVersionNo")).append("\n");
        sb.append("- 锁定规则配置 ID：").append(plan.ruleConfigId()).append("\n\n");

        sb.append("## 二、证据快照清单与版本\n\n");
        sb.append("快照时间：").append(mdSafe(DevJson.str(snapshot.get("snapshotAt")))).append("\n\n");

        sb.append("### 1. 已审批正式评价（仅来自表 19 正式快照）\n\n");
        List<Object> evals = DevJson.asList(snapshot.get("officialEvaluations"));
        if (evals != null && !evals.isEmpty()) {
            for (Object eo : evals) {
                Map<String, Object> e = DevJson.asMap(eo);
                if (e != null) {
                    sb.append("- [").append(mdSafe(DevJson.str(e.get("refId")))).append("] ")
                            .append(mdSafe(e.get("periodLabel"))).append("：绩效 ")
                            .append(mdSafe(e.get("performanceRating"))).append("，潜力 ")
                            .append(mdSafe(e.get("potentialLevel"))).append("，准备度 ")
                            .append(mdSafe(e.get("successorReadiness"))).append("\n");
                }
            }
        } else {
            sb.append("- 暂无已审批正式评价记录\n");
        }

        sb.append("\n### 2. 已核实项目经历\n\n");
        List<Object> projects = DevJson.asList(snapshot.get("projects"));
        if (projects != null && !projects.isEmpty()) {
            for (Object po : projects) {
                Map<String, Object> p = DevJson.asMap(po);
                if (p != null) {
                    sb.append("- [").append(mdSafe(DevJson.str(p.get("refId")))).append("] ")
                            .append(mdSafe(p.get("projectName"))).append("（").append(mdSafe(p.get("roleInProject")))
                            .append("）：").append(mdSafe(p.get("outcomeSummary"))).append("\n");
                }
            }
        } else {
            sb.append("- 暂无已核实项目经历\n");
        }

        sb.append("\n### 3. 发展意愿\n\n");
        Map<String, Object> wish = DevJson.asMap(snapshot.get("wish"));
        if (wish != null) {
            sb.append("- 来源：").append(mdSafe(wish.get("sourceType")))
                    .append("，有效期至：").append(mdSafe(wish.get("validUntil"))).append("\n");
            sb.append("- 意向方向：").append(mdSafe(wish.get("targetDirection")))
                    .append("，轮岗范围：").append(mdSafe(wish.get("rotationScope")))
                    .append("，偏好方式：").append(mdSafe(String.join("、", DevJson.stringList(wish.get("preferredActions")))))
                    .append("\n");
        } else {
            sb.append("- 无当前生效的发展意愿快照\n");
        }

        sb.append("\n### 4. 岗位胜任标准\n\n");
        List<Object> comps = DevJson.asList(snapshot.get("competencyRequirements"));
        if (comps != null && !comps.isEmpty()) {
            for (Object co : comps) {
                Map<String, Object> c = DevJson.asMap(co);
                if (c != null) {
                    sb.append("- [").append(mdSafe(DevJson.str(c.get("refId")))).append("] ")
                            .append(mdSafe(c.get("title"))).append("：").append(mdSafe(c.get("content"))).append("\n");
                }
            }
        } else {
            sb.append("- 未配置匹配的 COMPETENCY 胜任标准\n");
        }

        sb.append("\n## 三、短中长期发展建议\n\n");
        if ("NEED_MORE_EVIDENCE".equals(plan.status())) {
            sb.append("当前证据完备度不足，未生成具体轮岗/培训课程处方，请先按下方缺口清单补充材料并参考访谈提纲沟通。\n\n");
        }
        List<Object> stages = draft != null ? DevJson.asList(draft.get("stages")) : null;
        if (stages != null) {
            for (Object so : stages) {
                Map<String, Object> sm = DevJson.asMap(so);
                if (sm == null) {
                    continue;
                }
                String stageCode = DevJson.str(sm.get("stage"));
                String stageLabel = DevJson.str(sm.get("stageLabel")) != null
                        ? DevJson.str(sm.get("stageLabel")) : DevConstants.stageLabel(stageCode);
                sb.append("### ").append(mdSafe(stageLabel)).append("\n\n");
                List<Object> actions = DevJson.asList(sm.get("actions"));
                if (actions == null || actions.isEmpty()) {
                    sb.append("（本阶段暂无已列入措施）\n\n");
                    continue;
                }
                sb.append("| 类型 | 措施标题 | 具体做法 | 预期产出 | 依据引用 | 复盘节点 |\n");
                sb.append("| --- | --- | --- | --- | --- | --- |\n");
                for (Object ao : actions) {
                    Map<String, Object> a = DevJson.asMap(ao);
                    if (a == null) {
                        continue;
                    }
                    String refsText = formatRefs(exportEvidence.project(a.get("evidenceRefs"), true));
                    sb.append("| ").append(mdSafe(DevConstants.actionTypeLabel(DevJson.str(a.get("actionType")))))
                            .append(" | ").append(mdSafe(a.get("title")))
                            .append(" | ").append(mdSafe(a.get("actionDetail")))
                            .append(" | ").append(mdSafe(a.get("expectedOutcome")))
                            .append(" | ").append(mdSafe(refsText))
                            .append(" | ").append(mdSafe(a.get("reviewMilestone")))
                            .append(" |\n");
                }
                sb.append("\n");
            }
        }

        sb.append("## 四、证据缺口与待核实假设\n\n");
        sb.append("证据完备度结论：").append(mdSafe(plan.evidenceLevel()));
        if ("PARTIAL".equals(plan.evidenceLevel())) {
            sb.append("（部分证据不足，以下建议存在待核实假设）");
        }
        sb.append("\n\n");
        if (missing.isEmpty()) {
            sb.append("- 当前无未满足的门禁缺口\n");
        } else {
            for (Object mo : missing) {
                Map<String, Object> m = DevJson.asMap(mo);
                if (m != null) {
                    sb.append("- 【").append(mdSafe(m.get("label"))).append("】").append(mdSafe(m.get("reason")))
                            .append("；建议：").append(mdSafe(m.get("actionHint"))).append("\n");
                }
            }
        }

        Map<String, Object> assessment = DevJson.asMap(snapshot.get("evidenceAssessment"));
        List<Object> assumptions = assessment != null ? DevJson.asList(assessment.get("assumptions")) : null;
        if (assumptions != null && !assumptions.isEmpty()) {
            sb.append("\n待核实假设提示：\n");
            for (Object ao : assumptions) {
                sb.append("- ").append(mdSafe(ao)).append("\n");
            }
        }

        sb.append("\n## 五、管理者修改说明与确认信息\n\n");
        if (managerView && revisions != null && !revisions.isEmpty()) {
            sb.append("近期修订记录（共 ").append(revisions.size()).append(" 条）：\n\n");
            int limit = Math.min(5, revisions.size());
            for (int i = 0; i < limit; i++) {
                RevisionInfo r = revisions.get(i);
                Map<String, Object> diff = DevJson.mapFromJson(r.diffSummaryJson());
                sb.append("- 第 ").append(r.revision()).append(" 版：")
                        .append(mdSafe(r.editNote())).append("（新增 ")
                        .append(diff == null ? 0 : DevJson.intOr(diff.get("addedCount"), 0))
                        .append(" / 删除 ").append(diff == null ? 0 : DevJson.intOr(diff.get("removedCount"), 0))
                        .append(" / 修改 ").append(diff == null ? 0 : DevJson.intOr(diff.get("modifiedCount"), 0))
                        .append("）\n");
            }
            sb.append("\n");
        }
        sb.append("- 管理者沟通纪要：").append(mdSafe(plan.managerSummary())).append("\n");
        sb.append("- 人工确认人用户 ID：").append(plan.confirmedBy() == null ? "尚未定稿" : plan.confirmedBy()).append("\n");
        sb.append("- 确认时间：").append(mdSafe(DevJson.iso(plan.confirmedAt()))).append("\n");
        sb.append("- 是否共享给员工本人：").append(plan.sharedWithEmployee() ? "是" : "否").append("\n\n");

        sb.append("## 六、沟通记录与员工反馈\n\n");
        if (comms == null || comms.isEmpty()) {
            sb.append("暂无沟通流水记录\n");
        } else {
            for (CommInfo c : comms) {
                String sourceLabel = DevConstants.SOURCE_EMPLOYEE_SELF.equals(c.feedbackSource())
                        ? "员工本人线上提交" : "管理者记录";
                sb.append("- [").append(mdSafe(DevJson.iso(c.createdAt()))).append("] ").append(sourceLabel);
                if (c.managerSummary() != null) {
                    sb.append("｜沟通纪要：").append(mdSafe(c.managerSummary()));
                }
                if (c.employeeFeedback() != null) {
                    sb.append("｜员工反馈：").append(mdSafe(c.employeeFeedback()));
                }
                if (c.nextReviewDate() != null) {
                    sb.append("｜下次复盘：").append(c.nextReviewDate());
                }
                sb.append("\n");
            }
        }

        sb.append("\n## 七、固定 AI 辅助与能力边界声明\n\n");
        sb.append(DevConstants.BOUNDARY_NOTICE).append("\n");
        return sb.toString();
    }

    private static String formatRefs(Object refsObj) {
        List<Object> refs = DevJson.asList(refsObj);
        if (refs == null || refs.isEmpty()) {
            return "—";
        }
        List<String> parts = new ArrayList<>();
        for (Object ro : refs) {
            Map<String, Object> r = DevJson.asMap(ro);
            if (r != null && r.get("id") == null) parts.add("来源待核");
            if (r != null && r.get("id") != null) {
                String label = DevJson.str(r.get("label"));
                parts.add(String.valueOf(r.get("id")) + (label != null ? "(" + label + ")" : ""));
            }
        }
        return parts.isEmpty() ? "—" : String.join("；", parts);
    }

    /**
     * 导出文本安全清洗：防 Markdown 链接/HTML 注入与表格竖线逃逸，并中和公式前缀（=、+、-、@）。
     */
    static String mdSafe(Object raw) {
        if (raw == null) {
            return "—";
        }
        String s = String.valueOf(raw).replace('\r', ' ').replace('\n', ' ').trim();
        if (s.isEmpty()) {
            return "—";
        }
        StringBuilder out = new StringBuilder(s.length() + 8);
        char first = s.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@') {
            out.append('\'');
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '[' -> out.append("\\[");
                case ']' -> out.append("\\]");
                case '(' -> out.append("\\(");
                case ')' -> out.append("\\)");
                case '|' -> out.append("\\|");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '`' -> out.append('\'');
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    // ================================================================== 内部小工具

    private static Long parseOptionalLong(Object raw, String fieldName) {
        if (raw == null || (raw instanceof String s && s.isBlank())) {
            return null;
        }
        try {
            return DevJson.toLong(raw);
        } catch (NumberFormatException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, fieldName + " 必须为数字");
        }
    }

    private static Long safeLong(Object o) {
        try {
            return DevJson.toLong(o);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String truncate(String s, int max) {
        return s == null ? null : (s.length() <= max ? s : s.substring(0, max));
    }

    private static int countActions(Map<String, Object> draft) {
        if (draft == null) {
            return 0;
        }
        int total = 0;
        List<Object> stages = DevJson.asList(draft.get("stages"));
        if (stages != null) {
            for (Object so : stages) {
                Map<String, Object> sm = DevJson.asMap(so);
                if (sm == null) {
                    continue;
                }
                List<Object> actions = DevJson.asList(sm.get("actions"));
                if (actions != null) {
                    total += actions.size();
                }
            }
        } else {
            List<Object> actions = DevJson.asList(draft.get("actions"));
            if (actions != null) {
                total += actions.size();
            }
        }
        return total;
    }

    private String extractRotationScope(PlanInfo plan) {
        Map<String, Object> snapshot = DevJson.mapFromJsonOrEmpty(plan.evidenceSnapshotJson());
        Map<String, Object> wish = DevJson.asMap(snapshot.get("wish"));
        return wish != null ? DevJson.str(wish.get("rotationScope")) : null;
    }

    private List<String> loadForbiddenPhrases(PlanInfo plan) {
        RuleConfigInfo rc = repository.findRuleConfigById(plan.companyId(), plan.ruleConfigId());
        if (rc != null) {
            return Thresholds.fromRuleConfig(rc).forbiddenLabelPhrases();
        }
        return DevConstants.DEFAULT_FORBIDDEN_PHRASES;
    }
}
