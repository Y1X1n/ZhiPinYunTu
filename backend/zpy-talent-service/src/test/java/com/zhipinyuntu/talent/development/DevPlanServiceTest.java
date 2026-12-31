package com.zhipinyuntu.talent.development;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.config.TalentProperties;
import com.zhipinyuntu.talent.development.dto.EmployeeSharedPlanView;
import com.zhipinyuntu.talent.development.model.DevModels.CommInfo;
import com.zhipinyuntu.talent.development.model.DevModels.EmployeeInfo;
import com.zhipinyuntu.talent.development.model.DevModels.PlanInfo;
import com.zhipinyuntu.talent.development.model.DevModels.RevisionInfo;
import com.zhipinyuntu.talent.development.model.DevModels.WishInfo;
import com.zhipinyuntu.talent.development.repository.DevRepository;
import com.zhipinyuntu.talent.development.repository.DevRepository.CommInsert;
import com.zhipinyuntu.talent.development.repository.DevRepository.PlanCompletionUpdate;
import com.zhipinyuntu.talent.development.repository.DevRepository.PlanInsert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DevPlanServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final DevRepository repository = mock(DevRepository.class);
    private final TalentAccessGuard guard = mock(TalentAccessGuard.class);
    private final TalentAuditService auditService = mock(TalentAuditService.class);
    private final EventPublisher eventPublisher = mock(EventPublisher.class);
    private final TalentProperties properties = new TalentProperties();

    private final DevEvidenceGate evidenceGate = new DevEvidenceGate(repository);
    private final DevActionGuard actionGuard = new DevActionGuard();
    private final DevOfflineGenerator offlineGenerator = new DevOfflineGenerator();

    private final DevPlanService service = new DevPlanService(
            repository, guard, auditService, evidenceGate, actionGuard, offlineGenerator,
            properties, eventPublisher, DevTestFixtures.txManager());

    private final EmployeeInfo emp = DevTestFixtures.employee(3L, 10L, 50L);

    @BeforeEach
    void setUp() {
        properties.setOfflineRuleMode(false);
        when(guard.require("dev:draft")).thenReturn(
                DevTestFixtures.context(1L, true, List.of(), 99L, "dev:draft"));
        when(repository.findEmployee(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(emp);
        when(repository.findPosition(eq(DevTestFixtures.COMPANY_ID), org.mockito.ArgumentMatchers.anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(1);
            return id == 60L
                    ? DevTestFixtures.position(60L, "投行项目负责人岗", "投行")
                    : DevTestFixtures.position(50L, "投行承做岗", "投行");
        });
        when(repository.findLockedKbPackage(DevTestFixtures.COMPANY_ID)).thenReturn(DevTestFixtures.kbPackage());
        when(repository.findActiveDevGateRule(DevTestFixtures.COMPANY_ID)).thenReturn(DevTestFixtures.ruleConfig());
        when(repository.findRuleConfigById(DevTestFixtures.COMPANY_ID, 900L)).thenReturn(DevTestFixtures.ruleConfig());
    }

    private void stubSufficientEvidence(String rotationScope) {
        WishInfo wish = DevTestFixtures.wish(3L, 3L, 1, "SUBMITTED", "EMPLOYEE_SELF",
                LocalDate.now().plusDays(120));
        WishInfo rotatedWish = new WishInfo(wish.id(), wish.companyId(), wish.employeeId(), wish.versionNo(),
                wish.status(), wish.targetPositionId(), wish.targetDirection(), rotationScope,
                wish.preferredActions(), wish.careerInterestText(), wish.concernsText(), wish.validUntil(),
                wish.sourceType(), wish.recordedBy(), wish.createdAt());
        when(repository.findLatestWish(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(rotatedWish);
        when(repository.countOfficialEvaluations(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(1L);
        when(repository.findRecentOfficialEvaluations(eq(DevTestFixtures.COMPANY_ID), eq(3L), anyInt()))
                .thenReturn(List.of(DevTestFixtures.evalRow(10L, "2026H1", "A", "HIGH")));
        when(repository.findVerifiedProjects(DevTestFixtures.COMPANY_ID, 3L))
                .thenReturn(List.of(DevTestFixtures.project(5L)));
        when(repository.findCompetencyItems(DevTestFixtures.COMPANY_ID, 500L))
                .thenReturn(List.of(DevTestFixtures.competency(1L, "IB_FIN", 60L, "投行", "IB_FIN")));
        when(repository.findDevMeasureItems(DevTestFixtures.COMPANY_ID, 500L)).thenReturn(List.of(
                DevTestFixtures.measure("M-TRN-1", "财务建模训练营", "TRAINING", "IB_FIN"),
                DevTestFixtures.measure("M-PRJ-1", "并购项目历练", "PROJECT_STRETCH", "IB_FIN"),
                DevTestFixtures.measure("M-MEN-1", "投行导师结对", "MENTORING", "IB_FIN")
        ));
    }

    // ------------------------------------------------------------------ createPlan

    @Test
    @SuppressWarnings("unchecked")
    void createPlanFreezesSnapshotLocksKbAndRulesAndPublishesKafkaAfterCommit() {
        stubSufficientEvidence("LOCAL_ONLY");
        when(repository.maxPlanVersionNo(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(2);
        when(repository.findRecentGeneratingPlan(eq(DevTestFixtures.COMPANY_ID), eq(3L), any(), any(), eq(3)))
                .thenReturn(null);
        when(repository.insertPlan(any())).thenReturn(300L);

        Map<String, Object> result = service.createPlan(Map.of("employeeId", 3L, "targetPositionId", 60L), "idem-001");

        assertThat(result.get("id")).isEqualTo(300L);
        assertThat(result.get("status")).isEqualTo("GENERATING");
        assertThat(result.get("generationStatus")).isEqualTo("PENDING");
        assertThat(result.get("versionNo")).isEqualTo(3);
        assertThat(result.get("evidenceLevel")).isEqualTo("SUFFICIENT");

        ArgumentCaptor<PlanInsert> insertCaptor = ArgumentCaptor.forClass(PlanInsert.class);
        verify(repository).insertPlan(insertCaptor.capture());
        PlanInsert ins = insertCaptor.getValue();
        assertThat(ins.evidenceLevel()).isEqualTo("SUFFICIENT");
        assertThat(ins.kbPackageId()).isEqualTo(500L);
        assertThat(ins.ruleConfigId()).isEqualTo(900L);
        assertThat(ins.activeTaskToken()).isNotBlank();

        Map<String, Object> snap = DevJson.mapFromJson(ins.evidenceSnapshotJson());
        assertThat(DevJson.stringList(snap.get("allowedRefIds")))
                .contains("EVAL:10", "PROJECT:5", "WISH:3", "COMPETENCY:IB_FIN");
        assertThat(snap.get("candidateMeasures")).isNotNull();
        assertThat(DevJson.asMap(snap.get("evidenceAssessment")).get("level")).isEqualTo("SUFFICIENT");
        assertThat(DevJson.asMap(snap.get("ruleConfigSnapshot")).get("forbiddenLabelPhrases")).isNotNull();
        assertThat(snap.get("idempotencyKey")).isEqualTo("idem-001");

        // 确认先 insertPlan（事务内）后 publish Kafka（提交后）
        InOrder order = inOrder(repository, eventPublisher);
        order.verify(repository).insertPlan(any());
        order.verify(eventPublisher).publish(eq("zpy.talent.devplan.requested"), eq("talent.devplan.requested"),
                argThat(payload -> {
                    Map<String, Object> m = DevJson.asMap(payload);
                    return m != null && Long.valueOf(300L).equals(DevJson.toLong(m.get("planId")))
                            && ins.activeTaskToken().equals(m.get("taskToken"));
                }));
    }

    @Test
    void createPlanEnforcesDevDraftOrgScope() {
        when(guard.require("dev:draft")).thenReturn(
                DevTestFixtures.context(1L, false, List.of(10L), null, "dev:draft"));
        EmployeeInfo outOfScopeEmp = DevTestFixtures.employee(3L, 88L, 50L);
        when(repository.findEmployee(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(outOfScopeEmp);

        assertBizCode(() -> service.createPlan(Map.of("employeeId", 3L), null), 20003);
        verify(repository, never()).insertPlan(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void createPlanIdempotencyKeyReusesExistingPlanWithoutNewVersionOrKafka() {
        PlanInfo existing = DevTestFixtures.plan(300L, 3L, "DRAFT", "DONE", "old-token",
                "SUFFICIENT", "{}", "{\"stages\":[]}", 1, false);
        when(repository.findPlanByIdempotencyKey(DevTestFixtures.COMPANY_ID, 3L, "dup-key")).thenReturn(existing);

        Map<String, Object> result = service.createPlan(Map.of("employeeId", 3L), "dup-key");
        assertThat(result.get("id")).isEqualTo(300L);
        assertThat(result.get("idempotentReplay")).isEqualTo(true);
        verify(repository, never()).insertPlan(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void createPlanDoubleClickWithoutKeyReusesRecentThreeSecondGeneratingTask() {
        stubSufficientEvidence("LOCAL_ONLY");
        when(repository.findLatestWish(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(
                DevTestFixtures.wish(3L, 3L, 1, "SUBMITTED", "EMPLOYEE_SELF", LocalDate.now().plusDays(60)));
        PlanInfo recent = DevTestFixtures.plan(299L, 3L, "GENERATING", "PENDING", "running-token",
                "SUFFICIENT", "{}", null, 0, false);
        when(repository.findRecentGeneratingPlan(eq(DevTestFixtures.COMPANY_ID), eq(3L), eq(60L), eq(3L), eq(3)))
                .thenReturn(recent);

        Map<String, Object> result = service.createPlan(Map.of("employeeId", 3L), null);
        assertThat(result.get("id")).isEqualTo(299L);
        assertThat(result.get("idempotentReplay")).isEqualTo(true);
        verify(repository, never()).insertPlan(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void createPlanOfflineModeGeneratesDraftLocallyWithoutKafkaAndTagsOfflineModel() {
        properties.setOfflineRuleMode(true);
        stubSufficientEvidence("NO_ROTATION"); // 同时验证离线生成也不强行推轮岗
        when(repository.maxPlanVersionNo(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(0);

        AtomicReference<PlanInsert> capturedInsert = new AtomicReference<>();
        when(repository.insertPlan(any())).thenAnswer(inv -> {
            capturedInsert.set(inv.getArgument(0));
            return 301L;
        });

        PlanInfo generating = DevTestFixtures.plan(301L, 3L, "GENERATING", "PENDING", null,
                "SUFFICIENT", null, null, 0, false);
        when(repository.findPlanById(301L)).thenAnswer(inv -> {
            String token = capturedInsert.get() != null ? capturedInsert.get().activeTaskToken() : null;
            return new PlanInfo(301L, DevTestFixtures.COMPANY_ID, 3L, 10L, "GJ0003", "模拟员工3",
                    "投行承做岗", "投行", "VP", "DP-1", 1, 60L, "投行项目负责人岗", 500L, 900L, 3L,
                    "GENERATING", "PENDING", token, "SUFFICIENT",
                    capturedInsert.get().evidenceSnapshotJson(), "[]", null, null, null, null,
                    null, null, null, false, 1L, 0L, java.time.OffsetDateTime.now(), java.time.OffsetDateTime.now());
        });

        ArgumentCaptor<PlanCompletionUpdate> completeCaptor = ArgumentCaptor.forClass(PlanCompletionUpdate.class);
        when(repository.casCompletePlan(eq(301L), anyString(), any())).thenReturn(true);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 301L)).thenAnswer(inv -> DevTestFixtures.withStatusAndShared(
                DevTestFixtures.plan(301L, 3L, "DRAFT", "DONE", "tok", "SUFFICIENT", "{}", "{}", 1, false),
                "DRAFT", false));

        Map<String, Object> result = service.createPlan(Map.of("employeeId", 3L), null);

        assertThat(generating).isNotNull();
        assertThat(result.get("status")).isEqualTo("DRAFT");
        verify(eventPublisher, never()).publish(anyString(), anyString(), any());
        verify(repository).casCompletePlan(eq(301L), anyString(), completeCaptor.capture());

        PlanCompletionUpdate u = completeCaptor.getValue();
        assertThat(u.status()).isEqualTo("DRAFT");
        assertThat(u.generationStatus()).isEqualTo("DONE");
        assertThat(u.aiDraftJson()).isEqualTo(u.currentDraftJson());
        assertThat(u.aiDraftJson()).contains("OFFLINE_RULE_ENGINE");
        verify(repository).insertRevision(eq(DevTestFixtures.COMPANY_ID), eq(301L), eq(1), eq(null),
                anyString(), eq(u.aiDraftJson()), anyString());
    }

    @Test
    void createPlanOfflineInsufficientGeneratesNeedMoreEvidenceBranchLocally() {
        properties.setOfflineRuleMode(true);
        stubSufficientEvidence("LOCAL_ONLY");
        when(repository.countOfficialEvaluations(DevTestFixtures.COMPANY_ID, 3L)).thenReturn(0L);
        when(repository.findRecentOfficialEvaluations(eq(DevTestFixtures.COMPANY_ID), eq(3L), anyInt()))
                .thenReturn(List.of());

        AtomicReference<PlanInsert> capturedInsert = new AtomicReference<>();
        when(repository.insertPlan(any())).thenAnswer(inv -> {
            capturedInsert.set(inv.getArgument(0));
            return 302L;
        });
        when(repository.findPlanById(302L)).thenAnswer(inv -> new PlanInfo(
                302L, DevTestFixtures.COMPANY_ID, 3L, 10L, "GJ0003", "模拟员工3",
                "投行承做岗", "投行", "VP", "DP-2", 1, 60L, "投行项目负责人岗", 500L, 900L, null,
                "GENERATING", "PENDING", capturedInsert.get().activeTaskToken(), "INSUFFICIENT",
                capturedInsert.get().evidenceSnapshotJson(), "[]", null, null, null, null,
                null, null, null, false, 1L, 0L, java.time.OffsetDateTime.now(), java.time.OffsetDateTime.now()));
        when(repository.casCompletePlan(eq(302L), anyString(), any())).thenReturn(true);

        Map<String, Object> result = service.createPlan(Map.of("employeeId", 3L), null);
        assertThat(result.get("status")).isEqualTo("NEED_MORE_EVIDENCE");

        ArgumentCaptor<PlanCompletionUpdate> cap = ArgumentCaptor.forClass(PlanCompletionUpdate.class);
        verify(repository).casCompletePlan(eq(302L), anyString(), cap.capture());
        assertThat(cap.getValue().status()).isEqualTo("NEED_MORE_EVIDENCE");
        assertThat(cap.getValue().discussionGuideJson().trim()).startsWith("[");
        verifyNoInteractions(eventPublisher);
    }

    // ------------------------------------------------------------------ ai-input

    @Test
    @SuppressWarnings("unchecked")
    void aiInputReturnsContract65JsonWithAllRefIdsAndRuleSnapshot() {
        Map<String, Object> snapshot = buildRichSnapshot("SUFFICIENT", "LOCAL_ONLY");
        String snapJson = DevJson.toJson(snapshot);
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "GENERATING", "PENDING", "tok-1",
                "SUFFICIENT", snapJson, null, 0, false);
        when(repository.findPlanById(300L)).thenReturn(plan);

        Map<String, Object> data = service.getAiInput(300L);
        for (String key : List.of("traceId", "planId", "employeeRef", "currentJob", "targetPosition",
                "officialEvaluations", "projects", "wish", "competencyRequirements",
                "candidateMeasures", "evidenceAssessment", "ruleConfigSnapshot")) {
            assertThat(data.containsKey(key)).as("key %s", key).isTrue();
        }
        List<Map<String, Object>> evals = (List<Map<String, Object>>) data.get("officialEvaluations");
        assertThat(evals.get(0).get("refId")).isEqualTo("EVAL:10");
        List<Map<String, Object>> projects = (List<Map<String, Object>>) data.get("projects");
        assertThat(projects.get(0).get("refId")).isEqualTo("PROJECT:5");
        Map<String, Object> wish = (Map<String, Object>) data.get("wish");
        assertThat(wish.get("refId")).isEqualTo("WISH:3");
        List<Map<String, Object>> comps = (List<Map<String, Object>>) data.get("competencyRequirements");
        assertThat(comps.get(0).get("refId")).isEqualTo("COMPETENCY:IB_FIN");

        List<Map<String, Object>> cms = (List<Map<String, Object>>) data.get("candidateMeasures");
        assertThat(cms.get(0)).containsKeys("measureId", "actionType", "title", "content", "targetDimensions",
                "applicableJobFamilies", "prerequisites", "suggestedDuration", "reviewCadence");
        Map<String, Object> rs = (Map<String, Object>) data.get("ruleConfigSnapshot");
        assertThat(rs.get("forbiddenLabelPhrases")).isInstanceOf(List.class);
    }

    // ------------------------------------------------------------------ ai-result

    @Test
    void aiResultWrongTokenOrNonGeneratingStatusReturnsAppliedFalseWithoutWrites() {
        PlanInfo donePlan = DevTestFixtures.plan(300L, 3L, "DRAFT", "DONE", "tok-1",
                "SUFFICIENT", "{}", "{\"stages\":[]}", 2, false);
        when(repository.findPlanById(300L)).thenReturn(donePlan);

        Map<String, Object> r1 = service.applyAiResult(300L, Map.of("taskToken", "tok-1", "status", "DONE"));
        assertThat(r1.get("applied")).isEqualTo(false);

        PlanInfo genPlan = DevTestFixtures.plan(300L, 3L, "GENERATING", "PENDING", "tok-right",
                "SUFFICIENT", "{}", null, 0, false);
        when(repository.findPlanById(300L)).thenReturn(genPlan);
        Map<String, Object> r2 = service.applyAiResult(300L, Map.of("taskToken", "tok-wrong", "status", "DONE"));
        assertThat(r2.get("applied")).isEqualTo(false);

        verify(repository, never()).casCompletePlan(any(Long.class), anyString(), any());
        verify(repository, never()).insertRevision(any(Long.class), any(Long.class), any(Integer.class),
                any(), any(), anyString(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aiResultDoneDraftAppliesJavaSecondGuardStoresIdenticalDraftAndRevisionOne() throws Exception {
        Map<String, Object> snapshot = buildRichSnapshot("SUFFICIENT", "NO_ROTATION");
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "GENERATING", "PENDING", "tok-1",
                "SUFFICIENT", DevJson.toJson(snapshot), null, 0, false);
        when(repository.findPlanById(300L)).thenReturn(plan);
        when(repository.casCompletePlan(eq(300L), eq("tok-1"), any())).thenReturn(true);

        List<Map<String, Object>> aiActions = new ArrayList<>();
        Map<String, Object> valid = aiAction("act-ok", "M-TRN-1", "TRAINING", "SHORT_TERM", "财务建模学习",
                List.of(Map.of("type", "EVAL", "id", "EVAL:10"), Map.of("type", "EVAL", "id", "EVAL:999")));
        aiActions.add(valid);
        aiActions.add(aiAction("bad-mid", "FAKE-COURSE", "TRAINING", "SHORT_TERM", "不存在课程",
                List.of(Map.of("id", "EVAL:10"))));
        Map<String, Object> customAi = aiAction("custom-ai", "M-TRN-1", "TRAINING", "SHORT_TERM", "AI自定义",
                List.of(Map.of("id", "EVAL:10")));
        customAi.put("isCustom", true);
        aiActions.add(customAi);
        aiActions.add(aiAction("rot-bad", "M-TRN-1", "ROTATION", "MID_TERM", "异地轮岗",
                List.of(Map.of("id", "WISH:3"))));
        aiActions.add(aiAction("label-bad", "M-TRN-1", "TRAINING", "SHORT_TERM", "你只能做承做",
                List.of(Map.of("id", "EVAL:10"))));
        aiActions.add(aiAction("ref-bad", "M-TRN-1", "TRAINING", "SHORT_TERM", "无依据",
                List.of(Map.of("id", "EVAL:777"))));

        Map<String, Object> planResult = new LinkedHashMap<>();
        planResult.put("outcomeType", "DRAFT");
        planResult.put("model", "deepseek-test");
        planResult.put("promptVersion", "AI-DVP-01:v1");
        planResult.put("stages", List.of(Map.of("stage", "SHORT_TERM", "actions", aiActions)));
        planResult.put("missingEvidence", List.of());
        planResult.put("discussionGuide", List.of(Map.of("question", "Q1", "purpose", "P1")));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskToken", "tok-1");
        body.put("status", "DONE");
        body.put("planResult", planResult);

        Map<String, Object> resp = service.applyAiResult(300L, body);
        assertThat(resp.get("applied")).isEqualTo(true);
        assertThat(resp.get("status")).isEqualTo("DRAFT");

        ArgumentCaptor<PlanCompletionUpdate> uCap = ArgumentCaptor.forClass(PlanCompletionUpdate.class);
        verify(repository).casCompletePlan(eq(300L), eq("tok-1"), uCap.capture());
        PlanCompletionUpdate u = uCap.getValue();
        assertThat(u.aiDraftJson()).isEqualTo(u.currentDraftJson());
        assertThat(u.discussionGuideJson().trim()).startsWith("[");

        JsonNode draftNode = JSON.readTree(u.aiDraftJson());
        assertThat(draftNode.get("outcomeType").asText()).isEqualTo("DRAFT");
        assertThat(draftNode.get("stages").isArray()).isTrue();
        assertThat(draftNode.get("stages")).hasSize(3);

        List<JsonNode> keptActions = new ArrayList<>();
        draftNode.get("stages").forEach(st -> st.get("actions").forEach(keptActions::add));
        assertThat(keptActions).hasSize(1);
        assertThat(keptActions.get(0).get("actionKey").asText()).isEqualTo("act-ok");
        assertThat(keptActions.get(0).get("evidenceRefs")).hasSize(1);
        assertThat(keptActions.get(0).get("evidenceRefs").get(0).get("id").asText()).isEqualTo("EVAL:10");

        JsonNode guardNode = JSON.readTree(u.guardReportJson());
        assertThat(guardNode.get("droppedItems").asInt()).isEqualTo(5);
        assertThat(guardNode.get("javaGuardApplied").asBoolean()).isTrue();

        ArgumentCaptor<String> snapCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Integer> revCap = ArgumentCaptor.forClass(Integer.class);
        verify(repository).insertRevision(eq(DevTestFixtures.COMPANY_ID), eq(300L), revCap.capture(),
                eq(null), anyString(), snapCap.capture(), anyString());
        assertThat(revCap.getValue()).isEqualTo(1);
        assertThat(snapCap.getValue()).isEqualTo(u.aiDraftJson());
    }

    @Test
    void aiResultDoneNeedMoreEvidenceStoresRawGuideArrayAndMissingFallbackAndRevisionOne() {
        Map<String, Object> snapshot = buildRichSnapshot("INSUFFICIENT", "LOCAL_ONLY");
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "GENERATING", "PENDING", "tok-nme",
                "INSUFFICIENT", DevJson.toJson(snapshot), null, 0, false);
        when(repository.findPlanById(300L)).thenReturn(plan);
        when(repository.casCompletePlan(eq(300L), eq("tok-nme"), any())).thenReturn(true);

        Map<String, Object> planResult = new LinkedHashMap<>();
        planResult.put("outcomeType", "NEED_MORE_EVIDENCE");
        planResult.put("missingEvidence", List.of()); // 空数组触发本地 evidence_snapshot 补齐
        planResult.put("discussionGuide", List.of(Map.of("question", "谈谈你的规划", "purpose", "核实意愿")));

        Map<String, Object> resp = service.applyAiResult(300L, Map.of(
                "taskToken", "tok-nme", "status", "DONE", "planResult", planResult));
        assertThat(resp.get("status")).isEqualTo("NEED_MORE_EVIDENCE");

        ArgumentCaptor<PlanCompletionUpdate> cap = ArgumentCaptor.forClass(PlanCompletionUpdate.class);
        verify(repository).casCompletePlan(eq(300L), eq("tok-nme"), cap.capture());
        PlanCompletionUpdate u = cap.getValue();
        assertThat(u.status()).isEqualTo("NEED_MORE_EVIDENCE");
        assertThat(u.generationStatus()).isEqualTo("DONE");
        assertThat(u.discussionGuideJson().trim()).startsWith("[").endsWith("]");
        assertThat(DevJson.listFromJson(u.missingEvidenceJson())).isNotEmpty();
        assertThat(DevJson.mapFromJson(u.currentDraftJson()).get("stages")).isEqualTo(List.of());

        verify(repository).insertRevision(eq(DevTestFixtures.COMPANY_ID), eq(300L), eq(1), eq(null),
                anyString(), anyString(), anyString());
    }

    @Test
    void aiResultFailedSetsGenerateFailedAndRecordsErrorInGuardReport() {
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "GENERATING", "PENDING", "tok-f",
                "SUFFICIENT", "{}", null, 0, false);
        when(repository.findPlanById(300L)).thenReturn(plan);
        when(repository.casCompletePlan(eq(300L), eq("tok-f"), any())).thenReturn(true);

        Map<String, Object> resp = service.applyAiResult(300L, Map.of(
                "taskToken", "tok-f", "status", "FAILED", "errorMessage", "AI 网关 503 配额超限"));
        assertThat(resp.get("applied")).isEqualTo(true);
        assertThat(resp.get("status")).isEqualTo("GENERATE_FAILED");

        ArgumentCaptor<PlanCompletionUpdate> cap = ArgumentCaptor.forClass(PlanCompletionUpdate.class);
        verify(repository).casCompletePlan(eq(300L), eq("tok-f"), cap.capture());
        assertThat(cap.getValue().status()).isEqualTo("GENERATE_FAILED");
        assertThat(cap.getValue().generationStatus()).isEqualTo("FAILED");
        assertThat(cap.getValue().guardReportJson()).contains("配额超限");
        verify(repository, never()).insertRevision(any(Long.class), any(Long.class), any(Integer.class),
                any(), any(), anyString(), anyString());
    }

    // ------------------------------------------------------------------ saveDraft / confirm

    @Test
    void saveDraftOnlyAllowedInDraftStatusOtherwise46004() {
        for (String st : List.of("NEED_MORE_EVIDENCE", "CONFIRMED", "COMMUNICATED", "GENERATING")) {
            when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(
                    DevTestFixtures.plan(300L, 3L, st, "DONE", "t", "SUFFICIENT", "{}", "{}", 1, true));
            assertBizCode(() -> service.saveDraft(300L, Map.of("expectedVersion", 1L,
                    "currentDraft", Map.of("stages", List.of()))), 46004);
        }
    }

    @Test
    void saveDraftOptimisticLockMismatchThrows40004() {
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "DRAFT", "DONE", "t", "SUFFICIENT",
                "{}", "{\"stages\":[]}", 5, false);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);
        assertBizCode(() -> service.saveDraft(300L, Map.of("expectedVersion", 4L,
                "currentDraft", Map.of("stages", List.of()))), 40004);
        verify(repository, never()).casSaveDraft(any(Long.class), any(Long.class), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void saveDraftAppendsNewRevisionComputesDiffAndWarnsWithoutBlocking() {
        String oldDraft = "{\"outcomeType\":\"DRAFT\",\"stages\":[{\"stage\":\"SHORT_TERM\",\"actions\":["
                + "{\"actionKey\":\"k1\",\"stage\":\"SHORT_TERM\",\"actionType\":\"TRAINING\",\"measureId\":\"M-TRN-1\",\"isCustom\":false,\"title\":\"旧标题\"},"
                + "{\"actionKey\":\"k2\",\"stage\":\"SHORT_TERM\",\"actionType\":\"TRAINING\",\"measureId\":\"M-TRN-1\",\"isCustom\":false,\"title\":\"待删项\"}"
                + "]}]}";
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "DRAFT", "DONE", "t", "SUFFICIENT",
                "{}", oldDraft, 2, false);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);
        when(repository.casSaveDraft(eq(300L), eq(2L), anyString())).thenReturn(true);
        when(repository.maxRevisionNo(300L)).thenReturn(1);

        Map<String, Object> newDraft = Map.of("stages", List.of(Map.of("stage", "SHORT_TERM", "actions", List.of(
                Map.of("actionKey", "k1", "actionType", "TRAINING", "measureId", "M-TRN-1", "isCustom", false,
                        "title", "新标题", "evidenceRefs", List.of(Map.of("id", "EVAL:10"))),
                Map.of("actionKey", "k3", "actionType", "MENTORING", "measureId", "", "isCustom", true,
                        "title", "自定义导师交流", "actionDetail", "每月深聊一次"),
                Map.of("actionKey", "k4", "actionType", "TRAINING", "measureId", "M-TRN-1", "isCustom", false,
                        "title", "该员工只能做执行岗", "evidenceRefs", List.of(Map.of("id", "EVAL:10")))
        ))));

        // 注意 k3 measureId="" 会被 DevJson.str 归一化为 null（isCustom=true 允许 null）
        Map<String, Object> resp = service.saveDraft(300L, Map.of(
                "expectedVersion", 2L, "editNote", "调整三项", "currentDraft", newDraft));

        assertThat(resp.get("version")).isEqualTo(3L);
        assertThat(resp.get("revision")).isEqualTo(2);
        Map<String, Object> diff = (Map<String, Object>) resp.get("diffSummary");
        assertThat(diff.get("addedCount")).isEqualTo(2);
        assertThat(diff.get("removedCount")).isEqualTo(1);
        assertThat(diff.get("modifiedCount")).isEqualTo(1);
        List<String> warnings = (List<String>) resp.get("warnings");
        assertThat(warnings).anyMatch(w -> w.contains("只能做"));

        ArgumentCaptor<String> draftSnapCap = ArgumentCaptor.forClass(String.class);
        verify(repository).insertRevision(eq(DevTestFixtures.COMPANY_ID), eq(300L), eq(2), eq(1L),
                eq("调整三项"), draftSnapCap.capture(), anyString());
        assertThat(draftSnapCap.getValue()).contains("自定义导师交流");
    }

    @Test
    void confirmRejectsNeedMoreEvidenceEvenWithSummaryOrDiscussionOnly() {
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "NEED_MORE_EVIDENCE", "DONE", "t",
                "INSUFFICIENT", "{}", "{\"stages\":[]}", 1, false);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);
        when(guard.require("dev:confirm")).thenReturn(
                DevTestFixtures.context(1L, true, List.of(), null, "dev:confirm"));

        assertBizCode(() -> service.confirmPlan(300L, Map.of(
                "expectedVersion", 1L, "managerSummary", "补充沟通纪要", "discussionOnly", true)), 46004);
        verify(repository, never()).casConfirmPlan(any(Long.class), any(Long.class), anyString(),
                any(), any(Long.class), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void confirmRequiresAtLeastOneActionOrNonBlankManagerSummaryOtherwise46006() {
        PlanInfo emptyPlan = DevTestFixtures.withDraft(
                DevTestFixtures.plan(300L, 3L, "DRAFT", "DONE", "t", "SUFFICIENT", "{}", null, 1, false),
                "{\"stages\":[{\"stage\":\"SHORT_TERM\",\"actions\":[]}]}");
        emptyPlan = DevTestFixtures.withManagerSummary(emptyPlan, null);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(emptyPlan);
        when(guard.require("dev:confirm")).thenReturn(
                DevTestFixtures.context(1L, true, List.of(), null, "dev:confirm"));
        when(repository.casConfirmPlan(eq(300L), eq(1L), anyString(), any(), eq(1L),
                org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(true);

        assertBizCode(() -> service.confirmPlan(300L, Map.of("expectedVersion", 1L)), 46006);

        Map<String, Object> resp = service.confirmPlan(300L, Map.of(
                "expectedVersion", 1L, "managerSummary", "已完成面对面沟通，先补充项目材料"));
        assertThat(resp.get("status")).isEqualTo("CONFIRMED");
        assertThat(resp.get("sharedWithEmployee")).isEqualTo(true);
        assertThat(resp.get("version")).isEqualTo(2L);
    }

    @Test
    void confirmWithCurrentDraftSavesRevisionAtomicallyAndSharesPerFlag() {
        String current = "{\"stages\":[{\"stage\":\"SHORT_TERM\",\"actions\":["
                + "{\"actionKey\":\"a1\",\"actionType\":\"TRAINING\",\"measureId\":\"M-TRN-1\",\"title\":\"既有措施\"}]}]}";
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "DRAFT", "DONE", "t", "SUFFICIENT", DevJson.toJson(buildRichSnapshot("SUFFICIENT","LOCAL_ONLY")), current, 4, false);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);
        when(guard.require("dev:confirm")).thenReturn(
                DevTestFixtures.context(1L, true, List.of(), null, "dev:confirm"));
        when(repository.casConfirmPlan(eq(300L), eq(4L), anyString(), any(), eq(1L),
                org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(true);
        when(repository.maxRevisionNo(300L)).thenReturn(3);

        Map<String, Object> finalDraft = Map.of("stages", List.of(Map.of("stage", "SHORT_TERM", "actions", List.of(
                Map.of("actionKey", "a1", "actionType", "TRAINING", "measureId", "M-TRN-1", "title", "最终措施", "evidenceRefs", List.of(Map.of("id","EVAL:10")))))));

        Map<String, Object> resp = service.confirmPlan(300L, Map.of(
                "expectedVersion", 4L, "shareWithEmployee", false, "currentDraft", finalDraft));
        assertThat(resp.get("status")).isEqualTo("CONFIRMED");
        assertThat(resp.get("sharedWithEmployee")).isEqualTo(false);
        assertThat(resp.get("version")).isEqualTo(5L);
        verify(repository, times(1)).insertRevision(eq(DevTestFixtures.COMPANY_ID), eq(300L), eq(4), eq(1L),
                anyString(), anyString(), anyString());
    }

    @Test
    void confirmAndDraftEndpointsForbidEmployeeWithoutManagerPermissionSoEmployeeCannotSelfApprove() {
        when(guard.require("dev:confirm")).thenThrow(new BizException(com.zhipinyuntu.common.error.CommonErrorCode.FORBIDDEN));
        when(guard.require("dev:draft")).thenThrow(new BizException(com.zhipinyuntu.common.error.CommonErrorCode.FORBIDDEN));

        assertBizCode(() -> service.confirmPlan(300L, Map.of()), 20003);
        assertBizCode(() -> service.saveDraft(300L, Map.of()), 20003);
        assertBizCode(() -> service.createPlan(Map.of("employeeId", 3L), null), 20003);

        verify(repository, never()).casConfirmPlan(any(Long.class), any(Long.class), anyString(),
                any(), any(Long.class), org.mockito.ArgumentMatchers.anyBoolean());
        verify(repository, never()).casSaveDraft(any(Long.class), any(Long.class), anyString());
    }

    // ------------------------------------------------------------------ getPlanView / myPlans

    @Test
    @SuppressWarnings("unchecked")
    void managerInScopeGetsFullPlanDetailWithGuardReportAndRevisionDiff() {
        when(guard.currentContext()).thenReturn(
                DevTestFixtures.context(1L, true, List.of(), null, "dev:view"));
        when(guard.require("dev:view")).thenReturn(
                DevTestFixtures.context(1L, true, List.of(), null, "dev:view"));

        String draftJson = "{\"outcomeType\":\"DRAFT\",\"stages\":[]}";
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "DRAFT", "DONE", "tok", "SUFFICIENT",
                "{\"kbPackageVersionNo\":2}", draftJson, 1, false);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);
        when(repository.findRevisions(300L)).thenReturn(List.of(
                DevTestFixtures.revision(300L, 1, "AI 初始稿", draftJson, null)));
        when(repository.findCommunicationsByPlan(300L)).thenReturn(List.of(
                DevTestFixtures.comm(1L, 300L, 3L, "MANAGER_RECORDED", "沟通纪要", null)));

        Map<String, Object> view = (Map<String, Object>) service.getPlanView(300L);
        for (String k : List.of("id", "employeeId", "employeeNo", "displayName", "planNo", "versionNo",
                "targetPositionId", "targetPositionName", "kbPackageId", "wishId", "status", "generationStatus",
                "evidenceLevel", "missingEvidence", "aiDraft", "currentDraft", "discussionGuide", "guardReport",
                "managerSummary", "confirmedBy", "confirmedAt", "sharedWithEmployee", "version",
                "evidenceSnapshot", "revisions", "communications")) {
            assertThat(view.containsKey(k)).as("manager field %s", k).isTrue();
        }
        assertThat(view.get("guardReport")).isInstanceOf(Map.class);
        assertThat(view.get("evidenceSnapshot")).isInstanceOf(Map.class);
        List<Map<String, Object>> revs = (List<Map<String, Object>>) view.get("revisions");
        assertThat(revs.get(0).get("diffSummary")).isInstanceOf(Map.class);
    }

    @Test
    void managerOutOfScopeCannotViewPlanInternalDetail() {
        when(guard.currentContext()).thenReturn(
                DevTestFixtures.context(1L, false, List.of(10L), 99L, "dev:view"));
        when(guard.require("dev:view")).thenReturn(
                DevTestFixtures.context(1L, false, List.of(10L), 99L, "dev:view"));
        PlanInfo plan = DevTestFixtures.withOrg(
                DevTestFixtures.plan(300L, 3L, "DRAFT", "DONE", "t", "SUFFICIENT", "{}", "{}", 0, false), 88L);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);

        assertBizCode(() -> service.getPlanView(300L), 20003);
    }

    @Test
    void employeeSelfSharedViewNeverLeaksGuardReportOrDiffSummaryOrInternalNotes() throws Exception {
        when(guard.currentContext()).thenReturn(
                DevTestFixtures.context(1003L, false, List.of(), 3L, "dev:wish_self"));
        when(guard.require("dev:view")).thenReturn(null);

        String draftJson = "{\"outcomeType\":\"DRAFT\",\"stages\":[{\"stage\":\"SHORT_TERM\",\"stageLabel\":\"短期（0–3个月）\","
                + "\"actions\":[{\"actionKey\":\"a1\",\"title\":\"沟通建议\",\"actionDetail\":\"内容\",\"diffSummary\":{\"secret\":1}}]}]}";
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "CONFIRMED", "DONE", "tok", "SUFFICIENT",
                "{\"secretSnapshot\":\"内部证据\"}", draftJson, 1, true);
        plan = new PlanInfo(plan.id(), plan.companyId(), plan.employeeId(), plan.employeeOrgId(), plan.employeeNo(),
                plan.displayName(), plan.currentPositionName(), plan.currentJobFamily(), plan.currentJobLevel(),
                plan.planNo(), plan.versionNo(), plan.targetPositionId(), plan.targetPositionName(), plan.kbPackageId(),
                plan.ruleConfigId(), plan.wishId(), plan.status(), plan.generationStatus(), plan.activeTaskToken(),
                plan.evidenceLevel(), plan.evidenceSnapshotJson(), plan.missingEvidenceJson(), plan.aiDraftJson(),
                draftJson, plan.discussionGuideJson(), "{\"secretPhrase\":\"内部禁词守卫细节\"}", "公开沟通总结",
                1L, java.time.OffsetDateTime.now(), true, 1L, 1L, java.time.OffsetDateTime.now(),
                java.time.OffsetDateTime.now());
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);
        when(repository.findCommunicationsByPlan(300L)).thenReturn(List.of(
                DevTestFixtures.comm(1L, 300L, 3L, "EMPLOYEE_SELF", null, "我的反馈")));

        Object viewObj = service.getPlanView(300L);
        assertThat(viewObj).isInstanceOf(EmployeeSharedPlanView.class);
        String json = new ObjectMapper().writeValueAsString(viewObj);
        JsonNode node = JSON.readTree(json);

        assertThat(node.get("guardReport").isNull()).isTrue();
        assertThat(json).contains("\"guardReport\":null");
        assertThat(json).doesNotContain("diffSummary");
        assertThat(json).doesNotContain("内部禁词守卫细节");
        assertThat(json).doesNotContain("内部证据");
        assertThat(node.has("revisions")).isFalse();
        assertThat(node.has("evidenceSnapshot")).isFalse();
        assertThat(node.has("aiDraft")).isFalse();
        assertThat(node.get("currentDraft").get("stages").isArray()).isTrue();
        assertThat(node.get("managerSummary").asText()).isEqualTo("公开沟通总结");
    }

    @Test
    void employeeSelfAccessUnsharedOrDraftPlanThrows46005AndOtherEmployeeThrows20003() {
        when(guard.currentContext()).thenReturn(
                DevTestFixtures.context(1003L, false, List.of(), 3L, "dev:wish_self"));
        when(guard.require("dev:view")).thenReturn(null);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(
                DevTestFixtures.plan(300L, 3L, "DRAFT", "DONE", "t", "SUFFICIENT", "{}", "{}", 1, false));
        assertBizCode(() -> service.getPlanView(300L), 46005);

        // 定稿但未共享同样 46005
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(
                DevTestFixtures.plan(300L, 3L, "CONFIRMED", "DONE", "t", "SUFFICIENT", "{}", "{}", 1, false));
        assertBizCode(() -> service.getPlanView(300L), 46005);

        // 他人员工身份
        when(guard.currentContext()).thenReturn(
                DevTestFixtures.context(1008L, false, List.of(), 8L, "dev:wish_self"));
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(
                DevTestFixtures.plan(300L, 3L, "CONFIRMED", "DONE", "t", "SUFFICIENT", "{}", "{}", 1, true));
        assertBizCode(() -> service.getPlanView(300L), 20003);
    }

    @Test
    void listMySharedPlansReturnsOnlyEmployeeVisibleSharedViews() {
        when(guard.requireSelfEmployee()).thenReturn(3L);
        when(guard.require("dev:wish_self")).thenReturn(
                DevTestFixtures.context(1003L, false, List.of(), 3L, "dev:wish_self"));

        PlanInfo shared = DevTestFixtures.plan(301L, 3L, "COMMUNICATED", "DONE", "t", "SUFFICIENT",
                "{}", "{\"stages\":[]}", 1, true);
        PlanInfo unsharedDraft = DevTestFixtures.plan(302L, 3L, "DRAFT", "DONE", "t", "SUFFICIENT",
                "{}", "{\"stages\":[]}", 1, false);
        when(repository.findSharedPlansForEmployee(DevTestFixtures.COMPANY_ID, 3L))
                .thenReturn(List.of(unsharedDraft, shared));
        when(repository.findCommunicationsByPlanIds(List.of(301L))).thenReturn(Map.of(
                301L, List.of(DevTestFixtures.comm(9L, 301L, 3L, "EMPLOYEE_SELF", null, "认可"))));

        List<EmployeeSharedPlanView> list = service.listMySharedPlans();
        assertThat(list).hasSize(1);
        assertThat(list.get(0).id()).isEqualTo(301L);
        assertThat(list.get(0).guardReport()).isNull();
        assertThat(list.get(0).communications()).hasSize(1);
    }

    // ------------------------------------------------------------------ communications

    @Test
    void employeeCommunicationWritesOnlyEmployeeFeedbackAndSetsCommunicatedWithoutOverwritingSummary() {
        when(guard.currentContext()).thenReturn(
                DevTestFixtures.context(1003L, false, List.of(), 3L, "dev:wish_self"));
        when(guard.require("dev:draft")).thenReturn(null);
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "CONFIRMED", "DONE", "t", "SUFFICIENT", "{}", "{}", 1, true);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);
        when(repository.insertCommunication(any())).thenReturn(55L);

        Map<String, Object> resp = service.addCommunication(300L, Map.of(
                "employeeFeedback", "我认可建议，希望多安排项目实践",
                "managerSummary", "员工试图篡改管理者纪要"));
        assertThat(resp.get("feedbackSource")).isEqualTo("EMPLOYEE_SELF");
        assertThat(resp.get("managerSummary")).isNull();

        ArgumentCaptor<CommInsert> cap = ArgumentCaptor.forClass(CommInsert.class);
        verify(repository).insertCommunication(cap.capture());
        assertThat(cap.getValue().feedbackSource()).isEqualTo("EMPLOYEE_SELF");
        assertThat(cap.getValue().managerSummary()).isNull();
        verify(repository).updatePlanAfterCommunication(300L, false, null, "COMMUNICATED");
    }

    @Test
    void employeeCommunicationBlankFeedback10001AndUnshared46005() {
        when(guard.currentContext()).thenReturn(
                DevTestFixtures.context(1003L, false, List.of(), 3L, "dev:wish_self"));
        when(guard.require("dev:draft")).thenReturn(null);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(
                DevTestFixtures.plan(300L, 3L, "CONFIRMED", "DONE", "t", "SUFFICIENT", "{}", "{}", 1, true));
        assertBizCode(() -> service.addCommunication(300L, Map.of("employeeFeedback", " ")), 10001);

        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(
                DevTestFixtures.plan(300L, 3L, "CONFIRMED", "DONE", "t", "SUFFICIENT", "{}", "{}", 1, false));
        assertBizCode(() -> service.addCommunication(300L, Map.of("employeeFeedback", "想法")), 46005);
        verify(repository, never()).insertCommunication(any());
    }

    @Test
    void managerCommunicationWritesManagerRecordedAndUpdatesSummaryAndStatus() {
        when(guard.currentContext()).thenReturn(
                DevTestFixtures.context(1L, true, List.of(), null, "dev:draft"));
        when(guard.require("dev:draft")).thenReturn(
                DevTestFixtures.context(1L, true, List.of(), null, "dev:draft"));
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "CONFIRMED", "DONE", "t", "SUFFICIENT", "{}", "{}", 1, true);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);
        when(repository.insertCommunication(any())).thenReturn(56L);

        Map<String, Object> resp = service.addCommunication(300L, Map.of(
                "managerSummary", "面谈确认优先推进财务建模", "nextReviewDate", LocalDate.now().plusDays(30).toString()));
        assertThat(resp.get("feedbackSource")).isEqualTo("MANAGER_RECORDED");
        assertThat(resp.get("managerSummary")).isEqualTo("面谈确认优先推进财务建模");
        verify(repository).updatePlanAfterCommunication(300L, true, "面谈确认优先推进财务建模", "COMMUNICATED");

        assertBizCode(() -> service.addCommunication(300L, Map.of()), 10001);
    }

    // ------------------------------------------------------------------ revisions / export

    @Test
    @SuppressWarnings("unchecked")
    void revisionsCompareAndRestoreAppendNewRevision() {
        when(guard.require("dev:view")).thenReturn(
                DevTestFixtures.context(1L, true, List.of(), null, "dev:view"));
        when(guard.require("dev:draft")).thenReturn(
                DevTestFixtures.context(1L, true, List.of(), null, "dev:draft"));

        String d1 = "{\"stages\":[{\"stage\":\"SHORT_TERM\",\"actions\":[{\"actionKey\":\"a\",\"title\":\"A\"}]}]}";
        String d2 = "{\"stages\":[{\"stage\":\"SHORT_TERM\",\"actions\":[{\"actionKey\":\"a\",\"title\":\"B\"}]}]}";
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "DRAFT", "DONE", "t", "SUFFICIENT", "{}", d2, 3, false);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);
        when(repository.findRevisions(300L)).thenReturn(List.of(
                DevTestFixtures.revision(300L, 2, "第二版", d2, null),
                DevTestFixtures.revision(300L, 1, "第一版", d1, null)));

        Map<String, Object> compare = service.getRevisions(300L, 1, 2);
        Map<String, Object> diff = (Map<String, Object>) compare.get("diff");
        assertThat(diff.get("modifiedCount")).isEqualTo(1);
        assertThat((List<?>) compare.get("revisions")).hasSize(2);

        when(repository.findRevision(300L, 1)).thenReturn(
                DevTestFixtures.revision(300L, 1, "第一版", d1, null));
        when(repository.casSaveDraft(eq(300L), eq(3L), anyString())).thenReturn(true);
        when(repository.maxRevisionNo(300L)).thenReturn(2);

        Map<String, Object> restored = service.restoreRevision(300L, 1, Map.of("expectedVersion", 3L));
        assertThat(restored.get("revision")).isEqualTo(3);
        assertThat(restored.get("version")).isEqualTo(4L);
        assertThat(restored.get("restoredFrom")).isEqualTo(1);
        ArgumentCaptor<String> normalized = ArgumentCaptor.forClass(String.class);
        verify(repository).insertRevision(eq(DevTestFixtures.COMPANY_ID), eq(300L), eq(3), eq(1L),
                anyString(), normalized.capture(), anyString());
        assertThat(normalized.getValue()).contains("\"actionKey\":\"a\"", "\"title\":\"A\"").doesNotContain("\"title\":\"B\"");
        assertThat((List<?>) restored.get("issues")).isNotEmpty();
    }

    @Test
    void exportMarkdownContainsEvidenceStagesGapsConfirmerAndBoundaryAndNeutralizesInjection() {
        String actionTitle = "[点击钓鱼](http://evil.example) =HYPERLINK(\"http://evil\")";
        String draft = "{\"stages\":[{\"stage\":\"SHORT_TERM\",\"stageLabel\":\"短期（0–3个月）\","
                + "\"actions\":[{\"actionKey\":\"a\",\"actionType\":\"TRAINING\",\"title\":\"" + actionTitle.replace("\"", "\\\"") + "\","
                + "\"actionDetail\":\"=SUM(A1:A2)\",\"evidenceRefs\":[{\"type\":\"EVAL\",\"id\":\"EVAL:10\"}]}]}]}";
        Map<String, Object> snapshot = buildRichSnapshot("PARTIAL", "LOCAL_ONLY");
        PlanInfo plan = DevTestFixtures.plan(300L, 3L, "CONFIRMED", "DONE", "t", "PARTIAL",
                DevJson.toJson(snapshot), draft, 2, true);

        when(guard.currentContext()).thenReturn(
                DevTestFixtures.context(1L, true, List.of(), null, "dev:export"));
        when(guard.require("dev:export")).thenReturn(
                DevTestFixtures.context(1L, true, List.of(), null, "dev:export"));
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);
        when(repository.findRevisions(300L)).thenReturn(List.of());
        when(repository.findCommunicationsByPlan(300L)).thenReturn(List.of(
                DevTestFixtures.comm(1L, 300L, 3L, "EMPLOYEE_SELF", null, "员工反馈正文")));

        byte[] bytes = service.exportMarkdown(300L);
        String md = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);

        assertThat(md).contains("证据快照清单与版本")
                .contains("短中长期发展建议")
                .contains("证据缺口与待核实假设")
                .contains("确认人")
                .contains("员工反馈正文")
                .contains("不构成岗位任免");
        assertThat(md).doesNotContain("](http://evil.example)");
        assertThat(md).doesNotContain("| =SUM(A1:A2)");
        assertThat(md).contains("'=SUM");
        verify(auditService).record(eq(DevTestFixtures.COMPANY_ID), eq(1L), eq("USER"),
                eq("DEV_PLAN_EXPORT"), eq("DEV_PLAN"), eq("300"), anyString(), eq(null));
    }

    // ------------------------------------------------------------------ 辅助构造

    private static Map<String, Object> buildRichSnapshot(String level, String rotationScope) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("employeeId", 3L);
        snapshot.put("snapshotAt", java.time.OffsetDateTime.now().toString());
        Map<String, Object> empMap = new LinkedHashMap<>();
        empMap.put("positionId", 50L);
        empMap.put("positionName", "投行承做岗");
        empMap.put("jobFamily", "投行");
        empMap.put("jobLevel", "VP");
        snapshot.put("employee", empMap);
        snapshot.put("targetPosition", Map.of("positionId", 60L, "positionName", "投行项目负责人岗", "jobFamily", "投行"));
        snapshot.put("kbPackageVersionNo", 2);

        snapshot.put("officialEvaluations", List.of(Map.of(
                "refId", "EVAL:10", "evalId", 10, "periodLabel", "2026H1",
                "performanceRating", "A", "potentialLevel", "HIGH", "successorReadiness", "READY_1Y")));
        snapshot.put("projects", List.of(Map.of(
                "refId", "PROJECT:5", "projectId", 5, "projectCode", "P5", "projectName", "并购项目A",
                "roleInProject", "核心成员", "outcomeSummary", "交付2单")));
        snapshot.put("wish", Map.of(
                "refId", "WISH:3", "wishId", 3, "targetDirection", "投行负责人", "rotationScope", rotationScope,
                "preferredActions", List.of("TRAINING"), "careerInterestText", "喜欢承做", "concernsText", "无"));
        snapshot.put("competencyRequirements", List.of(Map.of(
                "refId", "COMPETENCY:IB_FIN", "itemCode", "IB_FIN", "title", "财务核查", "dimensionCode", "IB_FIN",
                "content", "掌握财务核查")));
        snapshot.put("candidateMeasures", List.of(
                Map.of("measureId", "M-TRN-1", "actionType", "TRAINING", "title", "财务建模训练营",
                        "content", "建模课", "targetDimensions", List.of("IB_FIN"),
                        "prerequisites", List.of(), "suggestedDuration", "4周", "reviewCadence", "双周复盘",
                        "jobFamily", "投行")));
        snapshot.put("allowedRefIds", List.of("EVAL:10", "PROJECT:5", "WISH:3", "COMPETENCY:IB_FIN"));
        snapshot.put("evidenceLabels", Map.of("EVAL:10", "2026H1 正式评价"));
        snapshot.put("evidenceAssessment", Map.of(
                "level", level,
                "checks", Map.of("hasOfficialEval", !"INSUFFICIENT".equals(level), "hasValidWish", !"INSUFFICIENT".equals(level)),
                "missingItems", List.of(Map.of("code", "MISSING_PROJECT_EXP", "label", "缺项目",
                        "reason", "无已核实项目", "actionHint", "补录", "actionRoute", "/talent/development/3"))));
        snapshot.put("ruleConfigSnapshot", Map.of(
                "forbiddenLabelPhrases", List.of("不适合做管理", "只能做", "必然晋升")));
        return snapshot;
    }

    private static Map<String, Object> aiAction(String key, String mid, String at, String stage,
                                                String title, Object refs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("actionKey", key);
        m.put("measureId", mid);
        m.put("actionType", at);
        m.put("stage", stage);
        m.put("title", title);
        m.put("rationale", "基于证据的建议");
        m.put("actionDetail", "具体执行做法");
        m.put("evidenceRefs", refs);
        return m;
    }

    private static void assertBizCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, int expectedCode) {
        assertThatThrownBy(call)
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(expectedCode);
    }

    @Test
    void frozenInsufficientEvidenceCannotBePromotedByDraftCallback() {
        var snapshot = buildRichSnapshot("INSUFFICIENT", "LOCAL_ONLY");
        var plan = DevTestFixtures.plan(300L, 3L, "GENERATING", "PENDING", "test-task",
                "INSUFFICIENT", DevJson.toJson(snapshot), null, 0, false);
        when(repository.findPlanById(300L)).thenReturn(plan);
        when(repository.casCompletePlan(eq(300L), eq("test-task"), any())).thenReturn(true);
        var resp = service.applyAiResult(300L, Map.of("taskToken", "test-task", "status", "DONE",
                "planResult", Map.of("outcomeType", "DRAFT", "discussionGuide", List.of("不应保留"),
                        "stages", List.of(Map.of("actions", List.of(Map.of("title", "不应保留")))))));
        assertThat(resp.get("status")).isEqualTo("NEED_MORE_EVIDENCE");
        var cap = ArgumentCaptor.forClass(PlanCompletionUpdate.class);
        verify(repository).casCompletePlan(eq(300L), eq("test-task"), cap.capture());
        assertThat(cap.getValue().guardReportJson()).contains("evidenceGateOverride");
        assertThat(cap.getValue().currentDraftJson()).doesNotContain("不应保留");
        assertThat(cap.getValue().discussionGuideJson()).doesNotContain("不应保留");
        assertThat(cap.getValue().missingEvidenceJson()).contains("MISSING_PROJECT_EXP");
    }

    @Test
    void confirmRechecksEarlierPartialDraftWithoutModifyingOriginal() {
        checkConfirmationLevel("PARTIAL", "PARTIAL");
    }

    @Test
    void confirmHonorsTheLowerOfPlanAndFrozenLevel() {
        checkConfirmationLevel("SUFFICIENT", "PARTIAL");
    }

    @Test
    void legacyDraftWithInsufficientSnapshotCannotBeConfirmed() {
        var plan = DevTestFixtures.plan(300L, 3L, "DRAFT", "DONE", "fixture", "SUFFICIENT",
                DevJson.toJson(buildRichSnapshot("INSUFFICIENT", "LOCAL_ONLY")), "{}", 4, false);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);
        when(guard.require("dev:confirm")).thenReturn(DevTestFixtures.context(1L, true, List.of(), null, "dev:confirm"));
        assertBizCode(() -> service.confirmPlan(300L, Map.of("expectedVersion", 4L, "managerSummary", "仅补充访谈")), 46004);
        verify(repository, never()).casConfirmPlan(any(Long.class), any(Long.class), anyString(),
                any(), any(Long.class), org.mockito.ArgumentMatchers.anyBoolean());
    }

    private void checkConfirmationLevel(String planLevel, String frozenLevel) {
        String draft = """
                {"stages":[{"stage":"SHORT_TERM","actions":[{"actionKey":"a1","actionType":"TRAINING",
                    "measureId":"M-TRN-1","title":"模拟培训","evidenceLevel":"HIGH","evidenceRefs":[{"id":"EVAL:10"}]}]}]}
                """;
        var plan = DevTestFixtures.plan(300L, 3L, "DRAFT", "DONE", "fixture", planLevel,
                DevJson.toJson(buildRichSnapshot(frozenLevel, "LOCAL_ONLY")), draft, 4, false);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID, 300L)).thenReturn(plan);
        when(guard.require("dev:confirm")).thenReturn(DevTestFixtures.context(1L, true, List.of(), null, "dev:confirm"));
        when(repository.casConfirmPlan(eq(300L), eq(4L), anyString(), any(), eq(1L), eq(false))).thenReturn(true);
        var result = service.confirmPlan(300L, Map.of("expectedVersion", 4L, "shareWithEmployee", false));
        assertThat(result.get("status")).isEqualTo("CONFIRMED");
        var cap = ArgumentCaptor.forClass(String.class);
        verify(repository).casConfirmPlan(eq(300L), eq(4L), cap.capture(), any(), eq(1L), eq(false));
        assertThat(cap.getValue()).contains("MEDIUM").doesNotContain("HIGH");
        verify(repository, never()).maxRevisionNo(300L);
        assertThat(plan.aiDraftJson()).contains("HIGH");
    }

    @Test
    void finalDraftReferencesMustResolveAgainstFrozenEntitiesEvenWithoutPayload() {
        var snap = buildRichSnapshot("SUFFICIENT","LOCAL_ONLY");
        snap.put("allowedRefIds",List.of("EVAL:10","EVAL:88"));
        String draft = """
            {"stages":[{"stage":"SHORT_TERM","actions":[{"actionKey":"a","actionType":"TRAINING",
             "measureId":"M-TRN-1","title":"培训","evidenceRefs":[{"id":"EVAL:88","label":"错误来源"}]}]}]}
            """;
        var plan = DevTestFixtures.plan(300L,3L,"DRAFT","DONE","t","SUFFICIENT",DevJson.toJson(snap),draft,4,false);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID,300L)).thenReturn(plan);
        when(guard.require("dev:confirm")).thenReturn(DevTestFixtures.context(1L,true,List.of(),null,"dev:confirm"));
        assertBizCode(() -> service.confirmPlan(300L,Map.of("expectedVersion",4L)),10002);
        assertBizCode(() -> service.confirmPlan(300L,Map.of("currentDraft",DevJson.mapFromJson(draft))),10002);
        verify(repository,never()).casConfirmPlan(any(Long.class),any(Long.class),anyString(),any(),any(Long.class),org.mockito.ArgumentMatchers.anyBoolean());
        var index = FrozenEvidence.of(plan);
        var mr = actionGuard.normalizeManualDraft(DevJson.mapFromJson(draft),300L,List.of(),"LOCAL_ONLY","SUFFICIENT",index,false);
        assertThat(mr.issues()).hasSize(1);
        assertThat(mr.draftObj().toString()).contains("来源待核").doesNotContain("错误来源");
    }

    @Test
    void sharedProjectionAndHumanSupplementAreDistinct() {
        var snapshot = buildRichSnapshot("PARTIAL","LOCAL_ONLY");
        var plan = DevTestFixtures.plan(300L,3L,"CONFIRMED","DONE","t","PARTIAL",DevJson.toJson(snapshot),"{}",4,true);
        var index = FrozenEvidence.of(plan);
        var ref = Map.of("id","EVAL:10","type","EVAL","label","自填名称","score",99);
        assertThat(index.project(List.of(ref),true).toString()).contains("2026H1 正式评价").doesNotContain("自填名称","score");
        assertThat(index.project(List.of(ref),false).toString()).contains("正式评价").doesNotContain("EVAL:10","2026H1","自填名称","score");
        var action = new LinkedHashMap<String,Object>(Map.of("title","复盘","actionDetail","导师点评","isCustom",true));
        Map<String,Object> draft = Map.of("actions", List.of(action));
        assertBizCode(() -> actionGuard.normalizeManualDraft(draft,300L,List.of(),"LOCAL_ONLY","PARTIAL",index,true),10002);
        action.put("rationale","经理与本人讨论");
        assertThat(actionGuard.normalizeManualDraft(draft,300L,List.of(),"LOCAL_ONLY","PARTIAL",index,true)
                .draftObj().toString()).contains("manualUncited=true");
        action.put("evidenceRefs",List.of(Map.of("id","EVAL:10","type","PROJECT")));
        assertBizCode(() -> actionGuard.normalizeManualDraft(draft,300L,List.of(),"LOCAL_ONLY","PARTIAL",index,true),10002);
    }

    @Test
    void actionFollowUpAppendsOnceAndChecksOwnerRevisionAndPreviousEvent() {
        String draft = """
                {"stages":[{"actions":[{"actionKey":"act-one"}]}]}
                """;
        var plan = DevTestFixtures.plan(300L,3L,"CONFIRMED","DONE","t","PARTIAL","{}",draft,4,true);
        var ctx = DevTestFixtures.context(1L,true,List.of(),null,"dev:draft");
        when(guard.currentContext()).thenReturn(ctx);
        when(guard.require("dev:draft")).thenReturn(ctx);
        when(repository.findPlan(DevTestFixtures.COMPANY_ID,300L)).thenReturn(plan);
        when(repository.lockPlan(DevTestFixtures.COMPANY_ID,300L)).thenReturn(plan);
        when(repository.maxRevisionNo(300L)).thenReturn(3);
        when(repository.insertCommunication(any())).thenReturn(44L);
        var body = new LinkedHashMap<String,Object>(Map.of("actionKey","act-one","ownerRole","MANAGER",
                "confirmedRevision",3,"actionStatus","DONE","clientEventId","demo","managerSummary","复盘完成"));
        assertBizCode(() -> service.addCommunication(300L,body),10002);
        body.put("reviewResult","演练清单已核实");
        assertThat(service.addCommunication(300L,body).get("actionStatus")).isEqualTo("DONE");
        var c = ArgumentCaptor.forClass(CommInsert.class);
        verify(repository).insertCommunication(c.capture());
        var comm = c.getValue();
        when(repository.findCommunicationsByPlan(300L)).thenReturn(List.of(new
              com.zhipinyuntu.talent.development.model.DevModels.CommInfo(44L,300L,3L,"MANAGER_RECORDED",1L,
              comm.managerSummary(),null,null,java.time.OffsetDateTime.now(),comm.followUp())));
        assertThat(service.addCommunication(300L,body).get("id")).isEqualTo(44L);
        body.put("reviewResult","内容改变");
        assertBizCode(() -> service.addCommunication(300L,body),40004);
        body.put("clientEventId","next");
        assertBizCode(() -> service.addCommunication(300L,body),40004);
        body.put("previousManagerEventId",44);
        body.put("confirmedRevision",2);
        assertBizCode(() -> service.addCommunication(300L,body),40004);
        body.put("confirmedRevision",3);
        body.put("actionStatus","BLOCKED");
        body.put("managerSummary","成果需补充第二轮复核");
        assertBizCode(() -> service.addCommunication(300L,body),10002);
        body.put("nextReviewDate","2000-01-01");
        assertBizCode(() -> service.addCommunication(300L,body),10002);
        body.put("nextReviewDate","2099-01-01");
        body.put("actionKey","missing");
        assertBizCode(() -> service.addCommunication(300L,body),10002);
        verify(repository,times(1)).insertCommunication(any());
        verify(repository,times(1)).updatePlanAfterCommunication(300L,false,null,"COMMUNICATED");
    }

    @Test
    void employeeFollowUpRequiresSharedActionAndCannotChangeManagerProgress() {
        String draft = """
                {"stages":[{"actions":[{"actionKey":"act-one"}]}]}
                """;
        var shared = DevTestFixtures.plan(300L,3L,"CONFIRMED","DONE","t","PARTIAL","{}",draft,4,true);
        var hidden = DevTestFixtures.plan(300L,3L,"CONFIRMED","DONE","t","PARTIAL","{}",draft,4,false);
        when(guard.currentContext()).thenReturn(DevTestFixtures.context(1003L,false,List.of(),3L,"dev:wish_self"));
        when(repository.findPlan(DevTestFixtures.COMPANY_ID,300L)).thenReturn(shared);
        when(repository.lockPlan(DevTestFixtures.COMPANY_ID,300L)).thenReturn(hidden,shared);
        when(repository.maxRevisionNo(300L)).thenReturn(3);
        when(repository.insertCommunication(any())).thenReturn(45L);
        var body = new LinkedHashMap<String,Object>(Map.of("actionKey","act-one",
                "clientEventId","evt-1","employeeFeedback","请协助安排练习"));
        assertBizCode(() -> service.addCommunication(300L,body),46005);
        body.put("actionStatus","DONE");
        assertBizCode(() -> service.addCommunication(300L,body),20003);
        body.remove("actionStatus");
        body.put("nextReviewDate","2099-01-01");
        assertBizCode(() -> service.addCommunication(300L,body),20003);
        body.remove("nextReviewDate");
        org.springframework.test.util.ReflectionTestUtils.setField(service,"pauseActionFollowUp",true);
        assertBizCode(() -> service.addCommunication(300L,body),46004);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"pauseActionFollowUp",false);
        var reply = service.addCommunication(300L,body);
        assertThat(reply.get("feedbackSource")).isEqualTo("EMPLOYEE_SELF");
        assertThat(reply.get("actionStatus")).isNull();
        assertThat(reply.get("managerSummary")).isNull();
        verify(repository,times(1)).insertCommunication(any());
        verify(repository,times(1)).updatePlanAfterCommunication(300L,false,null,"COMMUNICATED");
    }
}
