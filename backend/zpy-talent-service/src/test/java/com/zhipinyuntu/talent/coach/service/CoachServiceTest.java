package com.zhipinyuntu.talent.coach.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.storage.S3StorageClient;
import com.zhipinyuntu.talent.audit.TalentAuditService;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import com.zhipinyuntu.talent.coach.CoachConstants;
import com.zhipinyuntu.talent.coach.JsonSupport;
import com.zhipinyuntu.talent.coach.client.CoachAiClient;
import com.zhipinyuntu.talent.coach.domain.CoachSessionRow;
import com.zhipinyuntu.talent.coach.event.CoachEventPublisher;
import com.zhipinyuntu.talent.coach.repository.CoachJdbcRepository;
import com.zhipinyuntu.talent.coach.repository.CoachSessionDocRepository;
import com.zhipinyuntu.talent.config.TalentProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static com.zhipinyuntu.talent.coach.service.CoachTestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CoachServiceTest {

    private static final long CID = 1L;
    private static final long OWNER_ID = 100L;
    private static final long SID = 100L;

    @Mock
    private TalentAccessGuard accessGuard;
    @Mock
    private TalentAuditService auditService;
    @Mock
    private CoachJdbcRepository repo;
    @Mock
    private CoachSessionDocRepository docRepo;
    @Mock
    private CoachAiClient aiClient;
    @Mock
    private S3StorageClient s3;
    @Mock
    private CoachEventPublisher eventPublisher;
    @Mock
    private CoachInternalService internalService;
    @Mock
    private PlatformTransactionManager txManager;
    @Mock
    private EventPublisher rawEventPublisher;

    private TalentProperties props;
    private CoachService service;
    private final ObjectMapper om = new ObjectMapper();

    private TalentContext ownerCtx;

    @BeforeEach
    void setUp() {
        props = new TalentProperties();
        props.setOfflineRuleMode(false);
        service = new CoachService(accessGuard, auditService, props, repo, docRepo, aiClient, s3,
                eventPublisher, new CoachResumeSanitizer(), new CoachRuleEngine(), internalService, txManager);

        lenient().when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        ownerCtx = new TalentContext(OWNER_ID, CID, Set.of("INTERVIEWER"),
                Set.of(TalentPermissionCatalog.COACH_PRACTICE, TalentPermissionCatalog.COACH_VIEW_SELF),
                true, List.of(), null);
        lenient().when(accessGuard.require(anyString())).thenReturn(ownerCtx);
        lenient().doReturn(ownerCtx).when(accessGuard).requireAny(any(String[].class));
        lenient().when(aiClient.fetchUserSensitiveWords()).thenReturn(List.of());
    }

    /** 绑定一个内存行引用，模拟 PG CAS 成功更新，使 service 末尾重读拿到最新状态。 */
    private AtomicReference<CoachSessionRow> bindRow(CoachSessionRow initial) {
        AtomicReference<CoachSessionRow> ref = new AtomicReference<>(initial);
        lenient().when(repo.findSession(eq(CID), eq(initial.id()))).thenAnswer(inv -> ref.get());
        lenient().when(repo.casStartSession(eq(initial.id()), anyLong())).thenAnswer(inv -> {
            ref.updateAndGet(r -> CoachTestFixtures.copyWithState(r, "IN_PROGRESS", r.reportStatus(), null, r.version() + 1, null));
            return 1;
        });
        lenient().when(repo.casBeginReport(eq(initial.id()), any(), anyString())).thenAnswer(inv -> {
            String token = inv.getArgument(2);
            ref.updateAndGet(r -> CoachTestFixtures.copyWithState(r, "GENERATING_REPORT", "PENDING", null, r.version() + 1, token));
            return 1;
        });
        lenient().when(repo.casRetryReport(eq(initial.id()), anyString())).thenAnswer(inv -> {
            String token = inv.getArgument(1);
            ref.updateAndGet(r -> CoachTestFixtures.copyWithState(r, "GENERATING_REPORT", "PENDING", null, r.version() + 1, token));
            return 1;
        });
        lenient().when(repo.casResumeReport(eq(initial.id()), any())).thenAnswer(inv -> {
            ref.updateAndGet(r -> CoachTestFixtures.copyWithState(r, "IN_PROGRESS", "NONE", null, r.version() + 1, null));
            return 1;
        });
        lenient().when(repo.casAbort(eq(initial.id()), any())).thenAnswer(inv -> {
            ref.updateAndGet(r -> CoachTestFixtures.copyWithState(r, "ABORTED", "NONE", null, r.version() + 1, null));
            return 1;
        });
        lenient().when(repo.casApplyTurn(eq(initial.id()), anyInt(), anyLong(), anyBoolean(), any(), anyString()))
                .thenAnswer(inv -> {
                    boolean max = inv.getArgument(3);
                    String token = inv.getArgument(4);
                    ref.updateAndGet(r -> CoachTestFixtures.copyWithState(r,
                            max ? "GENERATING_REPORT" : "IN_PROGRESS",
                            max ? "PENDING" : r.reportStatus(),
                            r.turnCount() + 1, r.version() + 1, max ? token : null));
                    return 1;
                });
        return ref;
    }

    private Map<String, Object> baseDocFor(CoachSessionRow row) {
        return mongoDoc(row.id(), row.turnCount(), List.of(), List.of(), List.of());
    }

    // ==================================================================
    // 防剧透与 DTO 序列化
    // ==================================================================

    @Test
    void listCandidates_neverReturnsHiddenLayersOrHiddenNumbers() {
        Map<String, Object> cand = new LinkedHashMap<>();
        cand.put("id", 20L);
        cand.put("code", "CAND_IB_01");
        cand.put("label", "候选人 C-01");
        cand.put("jobFamily", "投行");
        cand.put("positionId", null);
        cand.put("resumeSnapshot", JsonSupport.parseMap(publicResumeJson()));
        cand.put("publicFacts", List.of(Map.of("factKey", "PUB_1", "text", "公开事实")));
        cand.put("attractionConcerns", List.of(Map.of("concernCode", "C1", "questionHint", "培养机制")));
        cand.put("hiddenLayers", hiddenLayers());
        when(repo.findCandidates(eq(CID), any())).thenReturn(List.of(cand));

        List<Map<String, Object>> list = service.listCandidates("投行");
        assertThat(list).hasSize(1);
        String json = JsonSupport.toJson(list);
        assertThat(list.get(0)).doesNotContainKey("hiddenLayers");
        assertThat(json).doesNotContain("layerText", "hiddenLayers", "4.6%", "42 家", "提前 3 天");
        assertThat(list.get(0)).containsKey("resumeSnapshot").containsKey("hiddenLayerCount");
    }

    @Test
    void getSession_inProgress_hasNoPlaybookNorLayerTextEvenWithUnlockedState() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 3, 3, null);
        bindRow(row);
        Map<String, Object> doc = mongoDoc(SID, 3, List.of(
                turn(1, "t1", "介绍一下背景", "我参与了 IPO 项目", List.of("PUB_1"), List.of("S_BACKGROUND"))),
                List.of("F_S"), List.of("F_S"));
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(doc);

        Map<String, Object> view = service.getSession(SID);
        String json = JsonSupport.toJson(view);
        assertThat(view).doesNotContainKeys("releasedPlaybook", "revealedPlaybook", "hiddenLayers", "candidatePersonaSnapshot");
        assertThat(json).doesNotContain("layerText", "4.6%", "42 家", "访谈提纲");
        assertThat(view.get("unlockedFactKeys")).asList().containsExactly("F_S");
        assertThat(view.get("publicResume")).isInstanceOf(Map.class);
        assertThat(view).containsKeys("scenarioName", "candidateLabel", "positionTitle", "expectedCompetencyBrief", "kbPackageId");
    }

    @Test
    void startSession_readyMovesToInProgressAndOmitsPlaybook() {
        CoachSessionRow row = session(SID, "READY", "NONE", 0, 0, null);
        bindRow(row);
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(baseDocFor(row));

        Map<String, Object> view = service.startSession(SID);
        assertThat(view.get("status")).isEqualTo("IN_PROGRESS");
        assertThat(view).doesNotContainKey("releasedPlaybook");
        verify(repo).casStartSession(SID, 0L);
    }

    @Test
    void getSession_completedIncludesReleasedPlaybookWithFirstRevealedTurnNo() {
        CoachSessionRow row = session(SID, "COMPLETED", "DONE", 3, 4, null);
        bindRow(row);
        Map<String, Object> doc = mongoDoc(SID, 3, List.of(
                turn(1, "t1", "介绍一下背景", "背景是...", List.of("F_S"), List.of("S_BACKGROUND")),
                turn(2, "t2", "你具体做了什么", "我设计了提纲", List.of("F_S"), List.of("A_PERSONAL_ACTION")),
                turn(3, "t3", "结果占比多少", "占比 4.6%", List.of("F_R"), List.of("R_QUANTIFIED_RESULT"))),
                List.of("F_S", "F_R"), List.of("F_S", "F_R"));
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(doc);

        Map<String, Object> view = service.getSession(SID);
        assertThat(view).containsKey("releasedPlaybook");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pb = (List<Map<String, Object>>) view.get("releasedPlaybook");
        assertThat(pb).hasSize(4);
        Map<String, Object> fA = pb.stream().filter(p -> "F_A".equals(p.get("factKey"))).findFirst().orElseThrow();
        assertThat(fA.get("unlocked")).isEqualTo(false);
        assertThat(fA.get("firstRevealedTurnNo")).isNull();
        Map<String, Object> fR = pb.stream().filter(p -> "F_R".equals(p.get("factKey"))).findFirst().orElseThrow();
        assertThat(fR.get("firstRevealedTurnNo")).isEqualTo(3);
        assertThat(String.valueOf(fR.get("layerText"))).contains("4.6%");
    }

    @Test
    void getReport_notDoneReturnsNullReportAndNeverLayerText() {
        CoachSessionRow row = session(SID, "GENERATING_REPORT", "PENDING", 3, 4, "tok-1");
        row = withReportFields(row, null, null, "{\"old\":\"report\"}", "{\"turnCount\":3}", null, null);
        bindRow(row);
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(baseDocFor(row));
        when(repo.listReviews(SID)).thenReturn(List.of());

        Map<String, Object> data = service.getReport(SID);
        assertThat(data.get("report")).isNull();
        assertThat(data.get("overallScore")).isNull();
        assertThat(data.get("boundaryNotice")).isEqualTo(CoachConstants.BOUNDARY_NOTICE);
        assertThat(data).containsKeys("ruleMetrics", "reviews", "revealedPlaybook", "dimensionScores");
        assertThat(JsonSupport.toJson(data.get("revealedPlaybook"))).doesNotContain("layerText");
        assertThat(JsonSupport.toJson(data)).doesNotContain("old");
    }

    @Test
    void getReport_doneReturnsReportObjectAndDimensionScoresAndReviews() {
        String reportJson = "{\"checkpoints\":[{\"checkpointCode\":\"CP1\"}],\"missedCheckpoints\":[{\"checkpointCode\":\"CP2\"}],\"summary\":\"总结\"}";
        String dsJson = "[{\"dimensionCode\":\"COVERAGE\",\"dimensionName\":\"覆盖\",\"weight\":25,\"rawScore\":80,\"adjustedScore\":80}]";
        CoachSessionRow row = session(SID, "COMPLETED", "DONE", 2, 3, "tok-1");
        row = withReportFields(row, new BigDecimal("80.0"), dsJson, reportJson, "{}", "{\"warnings\":[]}", "deepseek-chat");
        bindRow(row);
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(baseDocFor(row));
        List<Map<String, Object>> reviews = List.of(Map.of("id", 1L, "reviewScope", "OVERALL", "comment", "不错"));
        when(repo.listReviews(SID)).thenReturn(reviews);

        Map<String, Object> data = service.getReport(SID);
        assertThat(data.get("report")).isInstanceOf(Map.class);
        assertThat(data.get("overallScore")).isEqualTo(new BigDecimal("80.0"));
        assertThat(data.get("dimensionScores")).asList().hasSize(1);
        assertThat(data.get("reviews")).isEqualTo(reviews);
        assertThat(data.get("model")).isEqualTo("deepseek-chat");
    }

    // ==================================================================
    // 越权必须 20003（非 20001）
    // ==================================================================

    @Test
    void nonOwner_submitTurn_finish_abort_start_throw20003() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 3, 1, null);
        bindRow(row);
        doReturn(new TalentContext(200L, CID, Set.of("INTERVIEWER"), Set.of(), true, List.of(), null))
                .when(accessGuard).require(anyString());
        doReturn(new TalentContext(200L, CID, Set.of("INTERVIEWER"), Set.of(), true, List.of(), null))
                .when(accessGuard).requireAny(any(String[].class));

        Map<String, Object> body = map("clientTurnId", "ct-x", "text", "介绍一下背景");
        assertThatThrownBy(() -> service.submitTurn(SID, body))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        assertThatThrownBy(() -> service.finish(SID, Map.of("expectedVersion", 1)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        assertThatThrownBy(() -> service.abort(SID, Map.of()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        assertThatThrownBy(() -> service.startSession(SID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(aiClient, never()).coachTurn(any());
    }

    @Test
    void nonOwner_getSessionWithoutReviewPermission_throws20003Not20001() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 1, 1, null);
        bindRow(row);
        TalentContext otherUser = new TalentContext(200L, CID, Set.of("INTERVIEWER"), Set.of(), true, List.of(), null);
        doReturn(otherUser).when(accessGuard).requireAny(any(String[].class));
        doThrow(new BizException(CommonErrorCode.FORBIDDEN)).when(accessGuard)
                .requireAny(TalentPermissionCatalog.COACH_REVIEW_ORG, TalentPermissionCatalog.COACH_REVIEW_ALL);

        assertThatThrownBy(() -> service.getSession(SID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
    }

    @Test
    void nonExistentSession_throws44002Not20001() {
        when(repo.findSession(eq(CID), eq(999L))).thenReturn(null);
        assertThatThrownBy(() -> service.getSession(999L))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44002));
    }

    @Test
    void addReview_withoutPermissionThrows20003AndNotDoneThrows44008() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "PENDING", 2, 1, null);
        bindRow(row);
        doThrow(new BizException(CommonErrorCode.FORBIDDEN)).when(accessGuard)
                .require(TalentPermissionCatalog.COACH_REVIEW_FEEDBACK);
        assertThatThrownBy(() -> service.addReview(SID, map("comment", "复核意见")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));

        doReturn(ownerCtx).when(accessGuard).require(TalentPermissionCatalog.COACH_REVIEW_FEEDBACK);
        assertThatThrownBy(() -> service.addReview(SID, map("comment", "复核意见")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44008));
    }

    // ==================================================================
    // turns：幂等、物理裁剪、AI 失败 44005、Mongo CAS 冲突、auto finish
    // ==================================================================

    @Test
    void submitTurn_duplicateClientTurnIdReturnsStoredWithoutAiOrIncrement() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 2, 2, null);
        bindRow(row);
        Map<String, Object> stored = turn(2, "same-uuid", "原始提问", "候选人原回答", List.of("F_S"), List.of("S_BACKGROUND"));
        Map<String, Object> doc = mongoDoc(SID, 2, List.of(turn(1, "t1", "第一问", "答1", List.of(), List.of()), stored),
                List.of("F_S"), List.of("F_S"));
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(doc);

        Map<String, Object> data = service.submitTurn(SID, map("clientTurnId", "same-uuid", "text", "重复点击重发内容"));

        assertThat(data.get("turnNo")).isEqualTo(2);
        assertThat(data.get("turnCount")).isEqualTo(2);
        assertThat(data.get("idempotentReplay")).isEqualTo(true);
        Map<?, ?> turnView = (Map<?, ?>) data.get("turn");
        assertThat(turnView.get("text")).isEqualTo("原始提问");
        verify(aiClient, never()).coachTurn(any());
        verify(docRepo, never()).appendTurnCas(anyLong(), anyInt(), any(), any(), any());
        verify(repo, never()).casApplyTurn(anyLong(), anyInt(), anyLong(), anyBoolean(), any(), anyString());
        verify(eventPublisher, never()).publishCompleted(anyLong(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void submitTurn_unlocksMatchingLayersAndPhysicallyTrimsAiPayload() throws Exception {
        CoachSessionRow row = session(SID, "READY", "NONE", 0, 0, null);
        bindRow(row);
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(baseDocFor(row));
        when(docRepo.appendTurnCas(eq(SID), eq(0), any(), anyList(), anyList())).thenReturn(true);

        JsonNode aiJson = om.readTree("""
                {"answerText":"我个人设计了提纲，占比 4.6%","candidateQuestion":"团队培养机制怎样？",
                 "usedFactKeys":["F_R","F_HACK_NOT_UNLOCKED"],"intentTags":["DETAIL"],
                 "guardReport":{"warnings":[],"visitedNodes":["prepare_context"]},"model":"deepseek-chat","retrievalMode":"VECTOR"}
                """);
        when(aiClient.coachTurn(any())).thenReturn(aiJson);
        when(aiClient.kbSearch(any())).thenReturn(om.readTree(
                "{\"retrievalMode\":\"VECTOR\",\"items\":[{\"itemCode\":\"STAR-A\",\"kbType\":\"STAR_METHOD\",\"title\":\"行动追问\",\"snippet\":\"问个人行动\"}]}"));

        Map<String, Object> resp = service.submitTurn(SID, map("clientTurnId", "uuid-1", "text",
                "你个人具体做了什么？最终量化结果占比多少？"));

        ArgumentCaptor<Map<String, Object>> aiReqCaptor = ArgumentCaptor.forClass(Map.class);
        verify(aiClient).coachTurn(aiReqCaptor.capture());
        Map<String, Object> aiReq = aiReqCaptor.getValue();

        // 传给 AI 的 unlockedFactKeys 包含命中的 A 与 R
        List<String> sentKeys = (List<String>) aiReq.get("unlockedFactKeys");
        assertThat(sentKeys).containsExactlyInAnyOrder("F_A", "F_R");
        List<Map<String, Object>> sentLayers = (List<Map<String, Object>>) aiReq.get("unlockedLayers");
        assertThat(sentLayers).extracting(l -> l.get("factKey")).containsExactlyInAnyOrder("F_A", "F_R");
        for (Map<String, Object> l : sentLayers) {
            assertThat(l.keySet()).containsExactlyInAnyOrder("factKey", "triggerTags", "layerText");
        }
        // 未解锁的 S、T 层文本绝不在 AI 请求里
        String reqJson = JsonSupport.toJson(aiReq);
        assertThat(reqJson).doesNotContain("42 家", "6 亿元");
        // persona 字段是风格描述而非 persona 快照 JSON
        assertThat(String.valueOf(aiReq.get("persona"))).doesNotContain("F_R").doesNotContain("layerText");

        Map<String, Object> turnOut = (Map<String, Object>) resp.get("turn");
        assertThat(turnOut.get("responseSource")).isEqualTo("LLM");
        assertThat(turnOut.get("usedFactKeys")).asList().containsExactly("F_R"); // 幻觉 F_HACK 被剔除
        assertThat(resp.get("sessionStatus")).isEqualTo("IN_PROGRESS");
        assertThat(resp.get("turnCount")).isEqualTo(1);
        assertThat(resp.get("turnNo")).isEqualTo(1);
        verify(docRepo).appendTurnCas(eq(SID), eq(0), any(), anyList(), anyList());
    }

    @Test
    @SuppressWarnings("unchecked")
    void submitTurn_kbVectorFailureFallsBackToPgAndMarksDbFallbackWithoutBlocking() throws Exception {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 0, 1, null);
        bindRow(row);
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(baseDocFor(row));
        when(docRepo.appendTurnCas(eq(SID), eq(0), any(), anyList(), anyList())).thenReturn(true);
        when(aiClient.kbSearch(any())).thenThrow(new CoachAiClient.AiUpstreamException("Milvus down"));

        Map<String, Object> kbRow = new HashMap<>();
        kbRow.put("itemCode", "STAR-A-01");
        kbRow.put("kbType", "STAR_METHOD");
        kbRow.put("title", "个人行动追问");
        kbRow.put("content", "如何追问候选人本人分工");
        when(repo.findKbItems(eq(CID), eq(7L), anyList(), eq(true))).thenReturn(List.of(kbRow));
        when(aiClient.coachTurn(any())).thenReturn(om.readTree("{\"answerText\":\"我的回答\",\"usedFactKeys\":[]}"));

        Map<String, Object> resp = service.submitTurn(SID, map("clientTurnId", "uuid-kb", "text", "请介绍下背景"));

        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(aiClient).coachTurn(captor.capture());
        assertThat(captor.getValue().get("retrievalModeHint")).isEqualTo("DB_FALLBACK");
        assertThat((List<Map<String, Object>>) captor.getValue().get("knowledgeSnippets")).hasSize(1);
        assertThat(resp.get("turnNo")).isEqualTo(1);
    }

    @Test
    void submitTurn_retryAfterFailureAppendsOnceThenUsesStoredResponse() throws Exception {
        var row=session(SID,"IN_PROGRESS","NONE",0,1,null);
        bindRow(row);
        var first=baseDocFor(row);
        var stored=turn(1,"retry","请介绍下项目背景","项目背景",List.of("F_S"),List.of("S_BACKGROUND"));
        var replay=mongoDoc(SID,1,List.of(stored),List.of("F_S"),List.of("F_S"));
        when(docRepo.findOrInitDoc(eq(SID),anyLong(),anyLong())).thenReturn(first).thenReturn(first).thenReturn(replay);
        when(docRepo.appendTurnCas(eq(SID), eq(0), any(), anyList(), anyList())).thenReturn(true);
        when(aiClient.coachTurn(any())).thenThrow(new CoachAiClient.AiUpstreamException("unavailable"))
                .thenReturn(om.readTree("""
                    {"answerText":"项目背景","usedFactKeys":["F_S"],"intentTags":[],"guardReport":{},"model":"mock"}
                    """));
        var request=map("clientTurnId","retry","text","请介绍下项目背景");
        assertThatThrownBy(()->service.submitTurn(SID,request)).isInstanceOf(BizException.class);
        verify(docRepo,never()).appendTurnCas(anyLong(),anyInt(),any(),any(),any());
        assertThat(service.submitTurn(SID,request).get("turnCount")).isEqualTo(1);
        assertThat(service.submitTurn(SID,request).get("idempotentReplay")).isEqualTo(true);
        verify(aiClient,org.mockito.Mockito.times(2)).coachTurn(any());
        verify(docRepo).appendTurnCas(eq(SID),eq(0),any(),anyList(),anyList());
    }

    @Test
    void submitTurn_aiTurnFailureThrows44005AndPersistsNothing() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 0, 1, null);
        bindRow(row);
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(baseDocFor(row));
        when(aiClient.coachTurn(any())).thenThrow(new CoachAiClient.AiUpstreamException("HTTP 422 AI_CANDIDATE_GUARD_REJECTED"));

        assertThatThrownBy(() -> service.submitTurn(SID, map("clientTurnId", "uuid-f", "text", "请介绍下项目背景")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44005));

        verify(docRepo, never()).appendTurnCas(anyLong(), anyInt(), any(), any(), any());
        verify(repo, never()).casApplyTurn(anyLong(), anyInt(), anyLong(), anyBoolean(), any(), anyString());
        verify(eventPublisher, never()).publishCompleted(anyLong(), anyString());
    }

    @Test
    void submitTurn_mongoCasFailureThrows44004AndRollsBackPg() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 1, 2, null);
        bindRow(row);
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(baseDocFor(row));
        when(aiClient.coachTurn(any())).thenReturn(om.createObjectNode().put("answerText", "正常回答"));
        when(docRepo.appendTurnCas(eq(SID), eq(1), any(), anyList(), anyList())).thenReturn(false);

        assertThatThrownBy(() -> service.submitTurn(SID, map("clientTurnId", "uuid-cas", "text", "继续追问具体结果")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44004));
        verify(txManager).rollback(any());
        verify(eventPublisher, never()).publishCompleted(anyLong(), anyString());
    }

    @Test
    void submitTurn_invalidStatesAndOverMaxTurnsAndBadAudioKey() {
        CoachSessionRow completed = session(SID, "COMPLETED", "DONE", 3, 1, null);
        bindRow(completed);
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(baseDocFor(completed));
        assertThatThrownBy(() -> service.submitTurn(SID, map("clientTurnId", "c1", "text", "问题")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44003));

        CoachSessionRow maxed = session(SID, "IN_PROGRESS", "NONE", 24, 1, null);
        bindRow(maxed);
        assertThatThrownBy(() -> service.submitTurn(SID, map("clientTurnId", "c2", "text", "问题")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40003));

        CoachSessionRow normal = session(SID, "IN_PROGRESS", "NONE", 1, 1, null);
        bindRow(normal);
        assertThatThrownBy(() -> service.submitTurn(SID, map("clientTurnId", "c3", "text", "问题",
                "audioKey", "talent/coach/audio/999/other.wav")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44007));
        assertThatThrownBy(() -> service.submitTurn(SID, map("clientTurnId", "c4", "text", "问题",
                "audioKey", "talent/coach/audio/100/../100/x.wav")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44007));
        verify(aiClient, never()).coachTurn(any());
    }

    @Test
    void submitTurn_reachingMaxTurnsAutoFinishesAndPublishesKafkaAfterCommit() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 2, 2, null);
        // 将场景 maxTurns 缩到 3
        String scJson = scenarioSnapshotJson().replace("\"maxTurns\":24", "\"maxTurns\":3");
        row = new CoachSessionRow(row.id(), row.companyId(), row.interviewerUserId(), row.orgId(), row.scenarioId(),
                row.candidateProfileId(), row.resumeSource(), row.resumeSnapshotJson(), row.kbPackageId(), row.ruleConfigId(),
                scJson, row.candidatePersonaSnapshotJson(), row.mode(), row.status(), row.turnCount(), row.reportStatus(),
                row.activeReportToken(), row.overallScore(), row.dimensionScoresJson(), row.ruleMetricsJson(), row.reportJson(),
                row.guardReportJson(), row.aiModel(), row.promptVersion(), row.traceId(), row.errorMessage(),
                row.startedAt(), row.completedAt(), row.version(), row.createdAt(), row.updatedAt());
        AtomicReference<CoachSessionRow> ref = bindRow(row);
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(baseDocFor(row));
        when(docRepo.appendTurnCas(eq(SID), eq(2), any(), anyList(), anyList())).thenReturn(true);
        when(aiClient.coachTurn(any())).thenReturn(om.createObjectNode().put("answerText", "回答第三轮"));

        Map<String, Object> resp = service.submitTurn(SID, map("clientTurnId", "last-turn", "text", "最终结果如何？"));

        assertThat(resp.get("turnCount")).isEqualTo(3);
        assertThat(resp.get("remainingTurns")).isEqualTo(0);
        assertThat(resp.get("sessionStatus")).isEqualTo("GENERATING_REPORT");
        assertThat(resp.get("reportStatus")).isEqualTo("PENDING");
        assertThat(ref.get().activeReportToken()).isNotBlank();

        ArgumentCaptor<String> tokenCaptor = ArgumentCaptor.forClass(String.class);
        verify(eventPublisher, times(1)).publishCompleted(eq(SID), tokenCaptor.capture());
        assertThat(tokenCaptor.getValue()).isEqualTo(ref.get().activeReportToken());
        verify(txManager, never()).rollback(any());
    }

    @Test
    void submitTurn_offlineRuleModeUsesLocalTemplateWithoutAiAndTracksAsrCorrected() {
        props.setOfflineRuleMode(true);
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 0, 1, null);
        bindRow(row);
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(baseDocFor(row));
        when(docRepo.appendTurnCas(eq(SID), eq(0), any(), anyList(), anyList())).thenReturn(true);

        Map<String, Object> resp = service.submitTurn(SID, map("clientTurnId", "off-1", "text", "请介绍下项目背景",
                "rawAsrText", "请介绍下项日背景", "channel", "VOICE",
                "audioKey", "talent/coach/audio/100/u1.wav"));

        verify(aiClient, never()).coachTurn(any());
        Map<?, ?> t = (Map<?, ?>) resp.get("turn");
        assertThat(t.get("responseSource")).isEqualTo("RULE_TEMPLATE");
        assertThat(t.get("channel")).isEqualTo("RULE_TEMPLATE");
        assertThat(String.valueOf(t.get("candidateText"))).contains("IPO");
        assertThat(t.get("asrCorrected")).isEqualTo(true);
        assertThat(t.get("rawAsrText")).isEqualTo("请介绍下项日背景");
        assertThat(t.get("text")).isEqualTo("请介绍下项目背景");
        assertThat(t.get("audioOrigin")).isEqualTo("RECORDED");
    }

    @Test
    @SuppressWarnings("unchecked")
    void submitTurn_offlineTurnCount2WithAttractionEmitsCandidateQuestion() {
        props.setOfflineRuleMode(true);
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 2, 3, null);
        bindRow(row);
        Map<String, Object> doc = mongoDoc(SID, 2, List.of(
                turn(1, "t1", "背景", "答1", List.of("F_S"), List.of("S_BACKGROUND")),
                turn(2, "t2", "目标", "答2", List.of("F_T"), List.of("T_GOAL"))),
                List.of("F_S", "F_T"), List.of("F_S", "F_T"));
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(doc);
        when(docRepo.appendTurnCas(eq(SID), eq(2), any(), anyList(), anyList())).thenReturn(true);

        Map<String, Object> resp = service.submitTurn(SID, map("clientTurnId", "off-3", "text", "当时有什么难点和时间要求？"));
        Map<String, Object> t = (Map<String, Object>) resp.get("turn");
        assertThat(t.get("candidateQuestion")).isNotNull();
        assertThat(String.valueOf(t.get("candidateQuestion"))).contains("培养");
    }

    // ==================================================================
    // transcribe：WAV 校验、先 S3 后 ASR、失败 50002 不推进轮次
    // ==================================================================

    @Test
    void transcribe_validWavStoresS3BeforeAsrAndReturnsKeyTextDuration() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 1, 1, null);
        bindRow(row);
        byte[] wav = wavBytes(2000);
        MockMultipartFile file = new MockMultipartFile("file", "question.wav", "audio/wav", wav);
        when(aiClient.asr(eq(wav), eq("question.wav"))).thenReturn(new CoachAiClient.AsrResult("介绍一下项目背景", 1995L));

        Map<String, Object> data = service.transcribe(SID, file);
        assertThat(String.valueOf(data.get("audioKey"))).startsWith("talent/coach/audio/100/").endsWith(".wav");
        assertThat(data.get("rawAsrText")).isEqualTo("介绍一下项目背景");
        assertThat(data.get("durationMs")).isEqualTo(2000L);

        InOrder inOrder = inOrder(s3, aiClient);
        inOrder.verify(s3).put(startsWith("talent/coach/audio/100/"), eq(wav), eq("audio/wav"));
        inOrder.verify(aiClient).asr(eq(wav), eq("question.wav"));
        verify(repo, never()).casApplyTurn(anyLong(), anyInt(), anyLong(), anyBoolean(), any(), anyString());
        verify(docRepo, never()).appendTurnCas(anyLong(), anyInt(), any(), any(), any());
    }

    @Test
    void transcribe_asrFailureThrows50002AfterS3SaveWithoutAdvancingTurn() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 1, 1, null);
        bindRow(row);
        MockMultipartFile file = new MockMultipartFile("file", "q.wav", "audio/wav", wavBytes(1000));
        when(aiClient.asr(any(), anyString())).thenThrow(new CoachAiClient.AiUpstreamException("ASR 503"));

        assertThatThrownBy(() -> service.transcribe(SID, file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(50002));
        verify(s3).put(startsWith("talent/coach/audio/100/"), any(), eq("audio/wav"));
        verify(repo, never()).casApplyTurn(anyLong(), anyInt(), anyLong(), anyBoolean(), any(), anyString());
    }

    @Test
    void transcribe_rejectsNonWavBadMagicOversizeAndOver120sWithCorrectCodes() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 0, 0, null);
        bindRow(row);

        assertThatThrownBy(() -> service.transcribe(SID,
                new MockMultipartFile("file", "a.mp3", "audio/mpeg", wavBytes(100))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
        assertThatThrownBy(() -> service.transcribe(SID,
                new MockMultipartFile("file", "a.wav", "audio/wav", "NOT A WAV HEADER CONTENT 1234567890".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));

        byte[] oversize = new byte[(int) props.getMaxAudioBytes() + 10];
        oversize[0] = 'R';
        assertThatThrownBy(() -> service.transcribe(SID,
                new MockMultipartFile("file", "big.wav", "audio/wav", oversize)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60005));

        assertThatThrownBy(() -> service.transcribe(SID,
                new MockMultipartFile("file", "long.wav", "audio/wav", wavBytes(121_000))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60005));

        verify(aiClient, never()).asr(any(), anyString());
        verify(s3, never()).put(anyString(), any(), anyString());
    }

    // ==================================================================
    // TTS 与音频下载
    // ==================================================================

    @Test
    void tts_synthesizesAndCachesAndReturnsFromCacheOnSecondHit() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 1, 1, null);
        bindRow(row);
        Map<String, Object> doc = mongoDoc(SID, 1, List.of(turn(1, "t1", "问", "我的候选人回答", List.of(), List.of())),
                List.of(), List.of());
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong())).thenReturn(doc);

        byte[] fakeWav = wavBytes(500);
        when(s3.get("talent/coach/tts/100/1.wav")).thenThrow(new RuntimeException("not found")).thenReturn(fakeWav);
        when(aiClient.tts("我的候选人回答", "stella")).thenReturn(fakeWav);

        byte[] first = service.tts(SID, map("turnNo", 1));
        byte[] second = service.tts(SID, map("turnNo", 1));
        assertThat(first).isEqualTo(fakeWav);
        assertThat(second).isEqualTo(fakeWav);
        verify(aiClient, times(1)).tts("我的候选人回答", "stella");
        verify(s3).put("talent/coach/tts/100/1.wav", fakeWav, "audio/wav");
    }

    @Test
    void tts_aiFailureThrows50004AndOfflineThrows50004WithoutAi() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 1, 1, null);
        bindRow(row);
        when(docRepo.findOrInitDoc(eq(SID), anyLong(), anyLong()))
                .thenReturn(mongoDoc(SID, 1, List.of(turn(1, "t1", "问", "回答", List.of(), List.of())), List.of(), List.of()));
        when(s3.get(anyString())).thenThrow(new RuntimeException("miss"));
        when(aiClient.tts(anyString(), anyString())).thenThrow(new CoachAiClient.AiUpstreamException("tts down"));

        assertThatThrownBy(() -> service.tts(SID, map("turnNo", 1)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(50004));

        props.setOfflineRuleMode(true);
        assertThatThrownBy(() -> service.tts(SID, map("turnNo", 1)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(50004));
    }

    @Test
    void audio_validatesSessionPrefixAndBlocksTraversalAndCrossSession() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 1, 1, null);
        bindRow(row);

        for (String badKey : List.of("../100/x.wav", "talent/coach/audio/99/x.wav",
                "talent/coach/audio/100/../../99/x.wav", "talent/coach/audio/100/sub/dir.wav",
                "talent/coach/audio/100/..\\x.wav", "talent/coach/other/100/x.wav")) {
            assertThatThrownBy(() -> service.audio(SID, badKey, null))
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44007));
        }
        verify(s3, never()).get(anyString());

        byte[] wav = wavBytes(500);
        String goodKey = "talent/coach/audio/100/rec1.wav";
        when(s3.get(goodKey)).thenReturn(wav);
        assertThat(service.audio(SID, goodKey, "RECORDED").data()).isEqualTo(wav);
        String goodTts = "talent/coach/tts/100/1.wav";
        when(s3.get(goodTts)).thenReturn(wav);
        assertThat(service.audio(SID, goodTts, "TTS").data()).isEqualTo(wav);
    }

    // ==================================================================
    // 状态机：finish / abort / retry / resume / reviews
    // ==================================================================

    @Test
    void finish_lessThan2TurnsThrows44006AndDoesNotPublishKafka() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 1, 1, null);
        bindRow(row);
        assertThatThrownBy(() -> service.finish(SID, map("expectedVersion", 1L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44006));
        verify(repo, never()).casBeginReport(anyLong(), any(), anyString());
        verify(eventPublisher, never()).publishCompleted(anyLong(), anyString());
    }

    @Test
    void finish_onlineSetsGeneratingReportWithNewTokenAndPublishesAfterCommitAndIsIdempotent() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 2, 5, null);
        AtomicReference<CoachSessionRow> ref = bindRow(row);

        Map<String, Object> first = service.finish(SID, map("expectedVersion", 5L));
        assertThat(first.get("status")).isEqualTo("GENERATING_REPORT");
        assertThat(first.get("reportStatus")).isEqualTo("PENDING");
        String token = ref.get().activeReportToken();
        assertThat(token).isNotBlank();
        verify(eventPublisher, times(1)).publishCompleted(SID, token);

        // 重复点击 finish：幂等返回当前状态，不重新生成 token 不重复发 Kafka
        Map<String, Object> second = service.finish(SID, map("expectedVersion", 5L));
        assertThat(second.get("status")).isEqualTo("GENERATING_REPORT");
        assertThat(ref.get().activeReportToken()).isEqualTo(token);
        verify(eventPublisher, times(1)).publishCompleted(anyLong(), anyString());
        verify(repo, times(1)).casBeginReport(eq(SID), any(), anyString());
    }

    @Test
    void finish_offlineModeGeneratesReportSynchronouslyWithOfflineModelAndNoKafka() {
        props.setOfflineRuleMode(true);
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 2, 5, null);
        AtomicReference<CoachSessionRow> ref = bindRow(row);
        when(internalService.completeWithOfflineReport(eq(SID), anyString())).thenAnswer(inv -> {
            String token = ref.get().activeReportToken();
            ref.set(withReportFields(
                    CoachTestFixtures.copyWithState(ref.get(), "COMPLETED", "DONE", null, ref.get().version() + 1, token),
                    new BigDecimal("75.0"), "[]", "{\"summary\":\"离线报告\"}", "{}", "{}", CoachConstants.OFFLINE_MODEL));
            return true;
        });

        Map<String, Object> resp = service.finish(SID, map("expectedVersion", 5L));
        assertThat(resp.get("status")).isEqualTo("COMPLETED");
        assertThat(resp.get("reportStatus")).isEqualTo("DONE");
        verify(eventPublisher, never()).publishCompleted(anyLong(), anyString());
        verify(internalService).completeWithOfflineReport(eq(SID), anyString());
    }

    @Test
    void abort_transitionsAndProtectsCompletedAndTerminalIdempotent() {
        CoachSessionRow row = session(SID, "IN_PROGRESS", "NONE", 1, 1, null);
        bindRow(row);
        Map<String, Object> resp = service.abort(SID, map("expectedVersion", 1L));
        assertThat(resp.get("status")).isEqualTo("ABORTED");

        Map<String, Object> again = service.abort(SID, map("expectedVersion", 1L));
        assertThat(again.get("status")).isEqualTo("ABORTED");
        verify(repo, times(1)).casAbort(eq(SID), any());

        CoachSessionRow done = session(SID, "COMPLETED", "DONE", 2, 3, null);
        bindRow(done);
        assertThatThrownBy(() -> service.abort(SID, map("expectedVersion", 3L)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44003));
    }

    @Test
    void retryReport_onlyFailedCanRetry_completedProtectedAndEmitsKafka() {
        CoachSessionRow failed = session(SID, "REPORT_FAILED", "FAILED", 3, 4, "old-tok");
        AtomicReference<CoachSessionRow> ref = bindRow(failed);
        Map<String, Object> resp = service.retryReport(SID);
        assertThat(resp.get("status")).isEqualTo("GENERATING_REPORT");
        assertThat(resp.get("reportStatus")).isEqualTo("PENDING");
        assertThat(ref.get().activeReportToken()).isNotEqualTo("old-tok");
        verify(eventPublisher).publishCompleted(eq(SID), eq(ref.get().activeReportToken()));

        CoachSessionRow done = session(SID, "COMPLETED", "DONE", 3, 5, null);
        bindRow(done);
        assertThatThrownBy(() -> service.retryReport(SID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44003));
    }

    @Test
    void resumeReport_fromFailedReturnsInProgressPreservingTurnsAndClearsToken() {
        CoachSessionRow failed = session(SID, "REPORT_FAILED", "FAILED", 4, 6, "tok-stale");
        AtomicReference<CoachSessionRow> ref = bindRow(failed);
        Map<String, Object> resp = service.resumeReport(SID, map("expectedVersion", 6L));
        assertThat(resp.get("status")).isEqualTo("IN_PROGRESS");
        assertThat(resp.get("reportStatus")).isEqualTo("NONE");
        assertThat(resp.get("turnCount")).isEqualTo(4);
        verify(repo).casResumeReport(SID, 6L);
        verify(eventPublisher, never()).publishCompleted(anyLong(), anyString());
    }

    @Test
    void addReview_appendsWithoutTouchingReportAndValidatesScoreAndScope() {
        String dsJson = "[{\"dimensionCode\":\"STAR_PROBE\",\"adjustedScore\":72.5,\"weight\":30}]";
        CoachSessionRow row = session(SID, "COMPLETED", "DONE", 3, 2, "t");
        row = withReportFields(row, new BigDecimal("80.0"), dsJson, "{\"summary\":\"AI 原始报告\"}", "{}", "{}", "m");
        bindRow(row);
        Map<String, Object> inserted = map("id", 55L, "reviewScope", "DIMENSION", "dimensionCode", "STAR_PROBE",
                "originalScore", new BigDecimal("72.5"), "reviewScore", new BigDecimal("85"), "comment", "追问质量实际更好");
        when(repo.insertReview(eq(CID), eq(SID), eq(OWNER_ID), anyString(), any(), any(), any(), anyString()))
                .thenReturn(inserted);

        Map<String, Object> result = service.addReview(SID,
                map("reviewScope", "DIMENSION", "dimensionCode", "STAR_PROBE", "reviewScore", 85, "comment", "追问质量实际更好"));
        assertThat(result.get("id")).isEqualTo(55L);
        verify(repo).insertReview(eq(CID), eq(SID), eq(OWNER_ID), eq("DIMENSION"), eq("STAR_PROBE"),
                eq(new BigDecimal("72.5")), eq(new BigDecimal("85.0")), anyString());
        verify(auditService).record(eq(CID), eq(OWNER_ID), eq("USER"), eq("COACH_REPORT_REVIEWED"),
                eq("COACH_SESSION"), eq(String.valueOf(SID)), anyString(), isNull());
        // 从不调用任何覆盖 report_json 的更新方法
        verify(repo, never()).updateReportResultDone(anyLong(), anyString(), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        assertThatThrownBy(() -> service.addReview(SID, map("reviewScope", "OVERALL", "reviewScore", 120, "comment", "超分")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.addReview(SID, map("reviewScope", "DIMENSION", "reviewScore", 80, "comment", "缺维度")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
        assertThatThrownBy(() -> service.addReview(SID, map("reviewScope", "OVERALL", "reviewScore", 80)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
    }

    // ==================================================================
    // 创建会话幂等键与快照锁定
    // ==================================================================

    @Test
    void creationRejectsMissingOrDraftScoreRule() {
        when(repo.findScenario(CID, 10L)).thenReturn(map("enabled",true,"kbPackageId",7L,"ruleConfigId",8L));
        assertThatThrownBy(() -> service.createSession(map("scenarioId",10L,"candidateProfileId",20L), null))
                .isInstanceOf(BizException.class).hasMessageContaining("已发布");
        verify(repo).findPublishedScoreRule(CID, 8L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void createSession_locksSnapshotsAndSupportsIdempotencyKey() {
        Map<String, Object> scenario = new HashMap<>();
        scenario.put("id", 10L);
        scenario.put("code", "SC_STAR_IB");
        scenario.put("name", "投行 STAR");
        scenario.put("scenarioType", "STAR_BEHAVIOR");
        scenario.put("defaultMode", "FREE");
        scenario.put("jobFamily", "投行");
        scenario.put("positionId", 3L);
        scenario.put("kbPackageId", 7L);
        scenario.put("ruleConfigId", 8L);
        scenario.put("candidateStyle", "CONCISE");
        scenario.put("maxTurns", 24);
        scenario.put("enabled", true);
        scenario.put("expectedCheckpoints", List.of(Map.of("checkpointCode", "CP1", "dimensionCode", "COVERAGE", "label", "覆盖")));
        when(repo.findScenario(CID, 10L)).thenReturn(scenario);
        var published = com.zhipinyuntu.talent.rulecfg.DefaultRuleConfigs.coachScore();
        published.put("compliance", Map.of("promiseDeductionPerHit"," 7 "));
        when(repo.findPublishedScoreRule(CID, 8L)).thenReturn(JsonSupport.toJson(published));

        Map<String, Object> cand = new HashMap<>();
        cand.put("id", 20L);
        cand.put("code", "CAND_IB_01");
        cand.put("label", "候选人 C-01");
        cand.put("jobFamily", "投行");
        cand.put("positionId", 3L);
        cand.put("resumeSnapshot", JsonSupport.parseMap(publicResumeJson()));
        cand.put("publicFacts", List.of(Map.of("factKey", "PUB_1", "text", "公开事实")));
        cand.put("hiddenLayers", hiddenLayers());
        cand.put("attractionConcerns", List.of());
        when(repo.findCandidate(CID, 20L)).thenReturn(cand);
        when(repo.findPositionTitle(CID, 3L)).thenReturn("投行承做岗");
        when(repo.insertSession(eq(CID), eq(OWNER_ID), any(), eq(10L), eq(20L), eq("TEMPLATE"), anyMap(), eq(7L), eq(8L),
                anyMap(), anyMap(), eq("FREE"), eq(24), anyString()))
                .thenAnswer(inv -> {
                    Map<String, Object> scSnap = inv.getArgument(9);
                    Map<String, Object> pSnap = inv.getArgument(10);
                    assertThat(scSnap).containsKey("clientRequestKey")
                            .containsEntry("scoreRuleVersion", 2);
                    assertThat(JsonSupport.asMap(scSnap.get("lockedScoreRule")))
                            .containsEntry("promiseDeductionPerHit"," 7 ");
                    assertThat(JsonSupport.toJson(pSnap.get("hiddenLayers"))).contains("4.6%");
                    // 快照里公开简历不含隐藏 layerText
                    assertThat(inv.<Map<String, Object>>getArgument(6).toString()).doesNotContain("4.6%");
                    return session(123L, "READY", "NONE", 0, 0L, null);
                });

        Map<String, Object> data = service.createSession(map("scenarioId", 10L, "candidateProfileId", 20L, "mode", "FREE"), "idem-key-001");
        assertThat(data.get("id")).isEqualTo(123L);
        assertThat(data.get("status")).isEqualTo("READY");
        assertThat(data.get("reportStatus")).isEqualTo("NONE");
        assertThat(data.get("turnCount")).isEqualTo(0);
        assertThat(data.get("maxTurns")).isEqualTo(24);
        verify(repo).acquireSessionRequestLock(anyString());
    }

    @Test
    void createSession_disabledScenarioThrows44001() {
        Map<String, Object> disabled = new HashMap<>();
        disabled.put("id", 10L);
        disabled.put("enabled", false);
        when(repo.findScenario(CID, 10L)).thenReturn(disabled);
        assertThatThrownBy(() -> service.createSession(map("scenarioId", 10L), null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(44001));
    }

    @Test
    void rejectUnusablePublishedRuleBeforeCreatingSession() {
        when(repo.findScenario(CID, 10L)).thenReturn(map("enabled",true,"kbPackageId",7L,"ruleConfigId",8L));
        for (var extra : List.of(map("compliance",map("sensitiveDeductionPerHit",2.5)),
                map("coachScore",map("compliance",map("promiseDeductionPerHit","2.5"))),
                map("weights",map("COVERAGE",100.01,"STAR_PROBE",0,"QUESTION_QUALITY",0,
                        "ANCHOR_FEEDBACK",0,"ATTRACTION_COMPLIANCE",0)))) {
            var cfg = com.zhipinyuntu.talent.rulecfg.DefaultRuleConfigs.coachScore();
            cfg.putAll(extra);
            when(repo.findPublishedScoreRule(CID, 8L)).thenReturn(JsonSupport.toJson(cfg));
            assertThatThrownBy(() -> service.createSession(map("scenarioId",10L,"candidateProfileId",20L), null))
                    .isInstanceOf(BizException.class).hasMessageContaining("评分规则");
        }
        verify(repo,never()).findCandidate(anyLong(),anyLong());
    }
}
