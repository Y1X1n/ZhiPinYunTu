package com.zhipinyuntu.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.application.client.AiInterviewClient;
import com.zhipinyuntu.application.client.AiInterviewClient.AiCallException;
import com.zhipinyuntu.application.client.AiInterviewClient.FollowupDecision;
import com.zhipinyuntu.application.domain.Application;
import com.zhipinyuntu.application.domain.InterviewInvite;
import com.zhipinyuntu.application.domain.InterviewSession;
import com.zhipinyuntu.application.domain.InterviewSessionItem;
import com.zhipinyuntu.application.dto.AnswerRequest;
import com.zhipinyuntu.application.dto.AnswerResponse;
import com.zhipinyuntu.application.dto.CurrentQuestionView;
import com.zhipinyuntu.application.dto.SessionView;
import com.zhipinyuntu.application.dto.TranscribeResponse;
import com.zhipinyuntu.application.event.InterviewCompletedPayload;
import com.zhipinyuntu.application.repository.ApplicationRepository;
import com.zhipinyuntu.application.repository.InterviewInviteRepository;
import com.zhipinyuntu.application.repository.InterviewSessionRepository;
import com.zhipinyuntu.application.repository.TimelineRepository;
import com.zhipinyuntu.application.support.DirectTransactionManager;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.storage.S3StorageClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * InterviewRoomService 单测：start 状态守卫（40041/40042/40043/已完成视图/幂等/建会话 + 投递 INTERVIEWING + timeline）、
 * answers 作答推进（AI 追问 FOLLOW_UP 或 NEXT、失败降级 NEXT、追问作答、完成时邀约 COMPLETED + 投递 INTERVIEW_DONE +
 * timeline + Kafka 事件）、transcribe 校验（60001/60005/50002）与 S3 留存记录 audioKeys。
 */
@ExtendWith(MockitoExtension.class)
class InterviewRoomServiceTest {

    private static final long SEEKER_UID = 11L;
    private static final long OTHER_UID = 99L;
    private static final long HR_UID = 7L;
    private static final long COMPANY_ID = 5L;
    private static final long JOB_ID = 100L;
    private static final long APP_ID = 1001L;
    private static final long INVITE_ID = 500L;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Mock
    private ApplicationRepository applicationRepository;
    @Mock
    private TimelineRepository timelineRepository;
    @Mock
    private InterviewInviteRepository inviteRepository;
    @Mock
    private InterviewSessionRepository sessionRepository;
    @Mock
    private LazyExpiryService lazyExpiryService;
    @Mock
    private AiInterviewClient aiInterviewClient;
    @Mock
    private S3StorageClient s3StorageClient;
    @Mock
    private EventPublisher eventPublisher;

    private InterviewRoomService service;

    @BeforeEach
    void setUp() {
        service = new InterviewRoomService(applicationRepository, timelineRepository, inviteRepository,
                sessionRepository, lazyExpiryService, aiInterviewClient, s3StorageClient, eventPublisher,
                objectMapper, DirectTransactionManager.create());
    }

    private Application application(String status) {
        try {
            OffsetDateTime now = OffsetDateTime.now();
            return new Application(APP_ID, JOB_ID, COMPANY_ID, SEEKER_UID, "r-1",
                    objectMapper.readTree("{\"basic\":{\"name\":\"张三\"},\"skills\":[\"Java\"]}"),
                    "Java后端", "某某科技", status, "APPLY", 88, null, null, "DONE", 0, now, now);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private InterviewInvite invite(String status, boolean questionsReady, OffsetDateTime answerDeadline) {
        OffsetDateTime now = OffsetDateTime.now();
        String questions = questionsReady ? """
                [{"index":0,"text":"请介绍 JVM 内存模型","dimension":"专业能力","difficulty":"MEDIUM"},
                 {"index":1,"text":"讲一个你主导的项目","dimension":"经验匹配","difficulty":"HARD"}]
                """ : null;
        return new InterviewInvite(INVITE_ID, APP_ID, JOB_ID, COMPANY_ID, SEEKER_UID, HR_UID, status, "请按时参加",
                "Java基础", now.plusDays(1), answerDeadline, questions, questionsReady, false, now, now);
    }

    private InterviewInvite confirmedInvite() {
        return invite("CONFIRMED", true, OffsetDateTime.now().plusDays(3));
    }

    private InterviewSessionItem item(int index, String question, String dimension) {
        return new InterviewSessionItem(index, question, dimension, null, null, null, new ArrayList<>());
    }

    private InterviewSession session(InterviewSessionItem... items) {
        InterviewSession session = new InterviewSession();
        session.setId(String.valueOf(INVITE_ID));
        session.setInviteId(INVITE_ID);
        session.setApplicationId(APP_ID);
        session.setStatus("IN_PROGRESS");
        session.setItems(new ArrayList<>(List.of(items)));
        session.setCurrentIndex(0);
        session.setStartedAt(OffsetDateTime.now().toString());
        session.setItemScores(new ArrayList<>());
        return session;
    }

    // ------------------------------------------------------------------
    // start
    // ------------------------------------------------------------------

    @Test
    void start_confirmed_createsSessionMovesApplicationToInterviewingAndReturnsFirstQuestion() {
        InterviewInvite invite = confirmedInvite();
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(invite));
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("INVITED")));
        when(applicationRepository.updateStatus(APP_ID, "INVITED", "INTERVIEWING")).thenReturn(1);
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.empty());
        when(sessionRepository.save(any(InterviewSession.class))).thenAnswer(inv -> inv.getArgument(0));

        SessionView view = service.start(SEEKER_UID, INVITE_ID);

        assertThat(view.inviteId()).isEqualTo(INVITE_ID);
        assertThat(view.status()).isEqualTo("IN_PROGRESS");
        assertThat(view.total()).isEqualTo(2);
        assertThat(view.currentIndex()).isZero();
        assertThat(view.answeredCount()).isZero();
        assertThat(view.currentQuestion()).isNotNull();
        assertThat(view.currentQuestion().index()).isZero();
        assertThat(view.currentQuestion().text()).isEqualTo("请介绍 JVM 内存模型");
        assertThat(view.currentQuestion().dimension()).isEqualTo("专业能力");
        assertThat(view.currentQuestion().followupQuestion()).isNull();
        verify(applicationRepository).updateStatus(APP_ID, "INVITED", "INTERVIEWING");
        verify(timelineRepository).insert(APP_ID, "INVITED", "INTERVIEWING", "USER", SEEKER_UID, "候选人进入 AI 面试");
        ArgumentCaptor<InterviewSession> sessionCaptor = ArgumentCaptor.forClass(InterviewSession.class);
        verify(sessionRepository).save(sessionCaptor.capture());
        InterviewSession saved = sessionCaptor.getValue();
        assertThat(saved.getId()).isEqualTo(String.valueOf(INVITE_ID));
        assertThat(saved.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(saved.getItems()).hasSize(2);
        assertThat(saved.getItems().get(1).getDimension()).isEqualTo("经验匹配");
        assertThat(saved.getCurrentIndex()).isZero();
    }

    @Test
    void start_existingSession_isIdempotentAndDoesNotRecreate() {
        InterviewInvite invite = confirmedInvite();
        InterviewSession existing = session(item(0, "请介绍 JVM 内存模型", "专业能力"),
                item(1, "讲一个你主导的项目", "经验匹配"));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(invite));
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("INTERVIEWING")));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(existing));

        SessionView view = service.start(SEEKER_UID, INVITE_ID);

        assertThat(view.total()).isEqualTo(2);
        assertThat(view.currentIndex()).isZero();
        verify(sessionRepository, never()).save(any(InterviewSession.class));
        verify(applicationRepository, never()).updateStatus(anyLong(), anyString(), anyString());
        verifyNoInteractions(timelineRepository);
    }

    @Test
    void start_questionsNotReady_throws40043() {
        InterviewInvite invite = invite("CONFIRMED", false, OffsetDateTime.now().plusDays(3));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);

        assertThatThrownBy(() -> service.start(SEEKER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40043));
        verify(inviteRepository, never()).findByIdForUpdate(anyLong());
        verifyNoInteractions(sessionRepository);
    }

    @Test
    void start_expiredInvite_throws40042() {
        InterviewInvite pending = invite("CONFIRMED", true, OffsetDateTime.now().minusMinutes(1));
        InterviewInvite expired = invite("EXPIRED", true, pending.answerDeadline());
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pending), Optional.of(expired));
        when(lazyExpiryService.expireInviteIfDue(pending)).thenReturn(true);

        assertThatThrownBy(() -> service.start(SEEKER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40042));
        verifyNoInteractions(sessionRepository, applicationRepository);
    }

    @Test
    void start_declinedInvite_throws40041() {
        InterviewInvite invite = invite("DECLINED", false, OffsetDateTime.now().plusDays(3));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);

        assertThatThrownBy(() -> service.start(SEEKER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40041));
    }

    @Test
    void start_completedInvite_returnsCompletedView() {
        InterviewInvite invite = invite("COMPLETED", true, OffsetDateTime.now().minusDays(1));
        InterviewSession completed = session(item(0, "q0", "专业能力"));
        completed.setStatus("COMPLETED");
        completed.setCurrentIndex(1);
        completed.setCompletedAt("2026-12-21T11:00:00+08:00");
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(completed));

        SessionView view = service.start(SEEKER_UID, INVITE_ID);

        assertThat(view.status()).isEqualTo("COMPLETED");
        assertThat(view.currentIndex()).isNull();
        assertThat(view.currentQuestion()).isNull();
        assertThat(view.total()).isEqualTo(1);
        assertThat(view.completedAt()).isEqualTo(OffsetDateTime.parse("2026-12-21T11:00:00+08:00"));
        verify(inviteRepository, never()).findByIdForUpdate(anyLong());
        verify(applicationRepository, never()).updateStatus(anyLong(), anyString(), anyString());
    }

    @Test
    void start_otherSeeker_throws20003() {
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(confirmedInvite()));

        assertThatThrownBy(() -> service.start(OTHER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(lazyExpiryService, sessionRepository);
    }

    @Test
    void start_missingInvite_throws40040() {
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.start(SEEKER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40040));
    }

    // ------------------------------------------------------------------
    // session
    // ------------------------------------------------------------------

    @Test
    void getSession_noSession_throws40044() {
        InterviewInvite invite = confirmedInvite();
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getSession(SEEKER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40044));
    }

    @Test
    void getSession_inProgressWithPendingFollowup_exposesFollowupQuestion() {
        InterviewInvite invite = confirmedInvite();
        InterviewSessionItem first = item(0, "请介绍 JVM 内存模型", "专业能力");
        first.setAnswer("堆、栈、方法区");
        first.setFollowupQuestion("那垃圾回收算法呢？");
        InterviewSession existing = session(first, item(1, "讲一个你主导的项目", "经验匹配"));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(existing));

        SessionView view = service.getSession(SEEKER_UID, INVITE_ID);

        assertThat(view.status()).isEqualTo("IN_PROGRESS");
        assertThat(view.currentIndex()).isZero();
        assertThat(view.answeredCount()).isEqualTo(1);
        assertThat(view.currentQuestion().followupQuestion()).isEqualTo("那垃圾回收算法呢？");
    }

    @Test
    void getSession_completedSession_returnsCompletedView() {
        InterviewInvite invite = invite("COMPLETED", true, OffsetDateTime.now().minusDays(1));
        InterviewSession completed = session(item(0, "q0", "专业能力"), item(1, "q1", "经验匹配"));
        completed.setStatus("COMPLETED");
        completed.setCompletedAt("2026-12-21T11:00:00+08:00");
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(completed));

        SessionView view = service.getSession(SEEKER_UID, INVITE_ID);

        assertThat(view.status()).isEqualTo("COMPLETED");
        assertThat(view.total()).isEqualTo(2);
        assertThat(view.completedAt()).isEqualTo(OffsetDateTime.parse("2026-12-21T11:00:00+08:00"));
    }

    @Test
    void getSession_expiredInvite_throws40042() {
        InterviewInvite pending = confirmedInvite();
        InterviewInvite expired = invite("EXPIRED", true, pending.answerDeadline());
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(pending), Optional.of(expired));
        when(lazyExpiryService.expireInviteIfDue(pending)).thenReturn(true);

        assertThatThrownBy(() -> service.getSession(SEEKER_UID, INVITE_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40042));
        verifyNoInteractions(sessionRepository);
    }

    // ------------------------------------------------------------------
    // answers
    // ------------------------------------------------------------------

    @Test
    void answer_mainQuestion_followUpDecision_savesAnswerAndFollowupQuestion() {
        InterviewInvite invite = confirmedInvite();
        InterviewSession s = session(item(0, "请介绍 JVM 内存模型", "专业能力"),
                item(1, "讲一个你主导的项目", "经验匹配"));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(s));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INTERVIEWING")));
        when(aiInterviewClient.followup(eq("请介绍 JVM 内存模型"), anyString(), eq("Java后端"), anyList()))
                .thenReturn(new FollowupDecision("FOLLOW_UP", "那垃圾回收算法呢？"));

        AnswerResponse resp = service.answer(SEEKER_UID, INVITE_ID,
                new AnswerRequest(0, "  堆、栈、方法区，堆分新生代和老年代  ", false));

        assertThat(resp.action()).isEqualTo("FOLLOW_UP");
        assertThat(resp.followupQuestion()).isEqualTo("那垃圾回收算法呢？");
        assertThat(resp.currentIndex()).isZero();
        assertThat(resp.total()).isEqualTo(2);
        assertThat(resp.answeredCount()).isEqualTo(1);
        assertThat(resp.completed()).isNull();
        InterviewSessionItem item = s.getItems().get(0);
        assertThat(item.getAnswer()).isEqualTo("堆、栈、方法区，堆分新生代和老年代");
        assertThat(item.getFollowupQuestion()).isEqualTo("那垃圾回收算法呢？");
        assertThat(s.getCurrentIndex()).isZero();
        verify(sessionRepository).save(s);
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void answer_mainQuestion_nextDecision_advancesToNextQuestion() {
        InterviewInvite invite = confirmedInvite();
        InterviewSession s = session(item(0, "请介绍 JVM 内存模型", "专业能力"),
                item(1, "讲一个你主导的项目", "经验匹配"));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(s));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INTERVIEWING")));
        when(aiInterviewClient.followup(anyString(), anyString(), anyString(), anyList()))
                .thenReturn(new FollowupDecision("NEXT", null));

        AnswerResponse resp = service.answer(SEEKER_UID, INVITE_ID,
                new AnswerRequest(0, "详细回答了 JVM 内存结构与对象分配过程", null));

        assertThat(resp.action()).isEqualTo("NEXT");
        assertThat(resp.completed()).isFalse();
        assertThat(resp.currentIndex()).isEqualTo(1);
        assertThat(resp.answeredCount()).isEqualTo(1);
        assertThat(resp.total()).isEqualTo(2);
        assertThat(resp.currentQuestion()).isNotNull();
        assertThat(resp.currentQuestion().index()).isEqualTo(1);
        assertThat(resp.currentQuestion().text()).isEqualTo("讲一个你主导的项目");
        assertThat(resp.currentQuestion().dimension()).isEqualTo("经验匹配");
        assertThat(s.getCurrentIndex()).isEqualTo(1);
        assertThat(s.getItems().get(0).getFollowupQuestion()).isNull();
        verify(sessionRepository).save(s);
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void answer_mainQuestion_aiFailure_degradesToNext() {
        InterviewInvite invite = confirmedInvite();
        InterviewSession s = session(item(0, "请介绍 JVM 内存模型", "专业能力"),
                item(1, "讲一个你主导的项目", "经验匹配"));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(s));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INTERVIEWING")));
        when(aiInterviewClient.followup(anyString(), anyString(), anyString(), anyList()))
                .thenThrow(new AiCallException("AI 追问决策调用失败: timeout"));

        AnswerResponse resp = service.answer(SEEKER_UID, INVITE_ID,
                new AnswerRequest(0, "详细回答了 JVM 内存结构与对象分配过程", false));

        assertThat(resp.action()).isEqualTo("NEXT");
        assertThat(resp.completed()).isFalse();
        assertThat(resp.currentIndex()).isEqualTo(1);
        assertThat(s.getCurrentIndex()).isEqualTo(1);
        verify(sessionRepository).save(s);
    }

    @Test
    void answer_followupAnswer_advancesToNextQuestionWithoutAiCall() {
        InterviewInvite invite = confirmedInvite();
        InterviewSessionItem first = item(0, "请介绍 JVM 内存模型", "专业能力");
        first.setAnswer("堆、栈、方法区");
        first.setFollowupQuestion("那垃圾回收算法呢？");
        InterviewSession s = session(first, item(1, "讲一个你主导的项目", "经验匹配"));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(s));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);

        AnswerResponse resp = service.answer(SEEKER_UID, INVITE_ID,
                new AnswerRequest(0, "CMS 与 G1 的差异在于停顿时间与内存布局", true));

        assertThat(resp.action()).isEqualTo("NEXT");
        assertThat(resp.completed()).isFalse();
        assertThat(resp.currentIndex()).isEqualTo(1);
        assertThat(resp.answeredCount()).isEqualTo(1);
        assertThat(resp.currentQuestion().text()).isEqualTo("讲一个你主导的项目");
        assertThat(first.getFollowupAnswer()).isEqualTo("CMS 与 G1 的差异在于停顿时间与内存布局");
        verifyNoInteractions(aiInterviewClient, applicationRepository);
    }

    @Test
    void answer_lastQuestionFollowup_completesInterviewWithTimelineAndKafkaEvent() {
        InterviewInvite invite = confirmedInvite();
        InterviewSessionItem first = item(0, "请介绍 JVM 内存模型", "专业能力");
        first.setAnswer("堆、栈、方法区");
        first.setFollowupQuestion("那垃圾回收算法呢？");
        first.setFollowupAnswer("G1 按 Region 管理");
        InterviewSessionItem second = item(1, "讲一个你主导的项目", "经验匹配");
        second.setAnswer("主导了招聘平台匹配服务");
        second.setFollowupQuestion("具体怎么做的？");
        InterviewSession s = session(first, second);
        s.setCurrentIndex(1);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(s));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(invite));
        when(inviteRepository.updateStatus(INVITE_ID, "CONFIRMED", "COMPLETED")).thenReturn(1);
        Application app = application("INTERVIEWING");
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));
        when(applicationRepository.updateStatus(APP_ID, "INTERVIEWING", "INTERVIEW_DONE")).thenReturn(1);

        AnswerResponse resp = service.answer(SEEKER_UID, INVITE_ID,
                new AnswerRequest(1, "用 Kafka 解耦匹配评估并落库分数", true));

        assertThat(resp.action()).isEqualTo("NEXT");
        assertThat(resp.completed()).isTrue();
        assertThat(resp.currentIndex()).isEqualTo(2);
        assertThat(resp.total()).isEqualTo(2);
        assertThat(resp.currentQuestion()).isNull();
        assertThat(s.getStatus()).isEqualTo("COMPLETED");
        assertThat(s.getCompletedAt()).isNotNull();
        assertThat(s.getCurrentIndex()).isEqualTo(2);
        verify(inviteRepository).updateStatus(INVITE_ID, "CONFIRMED", "COMPLETED");
        verify(applicationRepository).updateStatus(APP_ID, "INTERVIEWING", "INTERVIEW_DONE");
        verify(timelineRepository).insert(APP_ID, "INTERVIEWING", "INTERVIEW_DONE", "USER", SEEKER_UID,
                "AI 面试完成，等待评估");
        ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publish(eq("zpy.interview.completed"), eq("interview.completed"),
                payloadCaptor.capture());
        InterviewCompletedPayload payload = (InterviewCompletedPayload) payloadCaptor.getValue();
        assertThat(payload.inviteId()).isEqualTo(INVITE_ID);
        assertThat(payload.applicationId()).isEqualTo(APP_ID);
        assertThat(payload.job().title()).isEqualTo("Java后端");
        assertThat(payload.resume().path("basic").path("name").asText()).isEqualTo("张三");
        assertThat(payload.items()).hasSize(2);
        InterviewCompletedPayload.CompletedItem item1 = payload.items().get(1);
        assertThat(item1.index()).isEqualTo(1);
        assertThat(item1.question()).isEqualTo("讲一个你主导的项目");
        assertThat(item1.dimension()).isEqualTo("经验匹配");
        assertThat(item1.answer()).isEqualTo("主导了招聘平台匹配服务");
        assertThat(item1.followupQuestion()).isEqualTo("具体怎么做的？");
        assertThat(item1.followupAnswer()).isEqualTo("用 Kafka 解耦匹配评估并落库分数");
        InterviewCompletedPayload.CompletedItem item0 = payload.items().get(0);
        assertThat(item0.followupQuestion()).isEqualTo("那垃圾回收算法呢？");
    }

    @Test
    void answer_lastQuestionMainNext_alsoCompletesInterview() {
        InterviewInvite invite = confirmedInvite();
        InterviewSession s = session(item(1, "讲一个你主导的项目", "经验匹配"));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(s));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("INTERVIEWING")));
        when(aiInterviewClient.followup(anyString(), anyString(), anyString(), anyList()))
                .thenReturn(new FollowupDecision("NEXT", null));
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(invite));
        when(inviteRepository.updateStatus(INVITE_ID, "CONFIRMED", "COMPLETED")).thenReturn(1);
        Application app = application("INTERVIEWING");
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(app));
        when(applicationRepository.updateStatus(APP_ID, "INTERVIEWING", "INTERVIEW_DONE")).thenReturn(1);

        AnswerResponse resp = service.answer(SEEKER_UID, INVITE_ID,
                new AnswerRequest(0, "我主导了匹配服务的架构设计与落地", false));

        assertThat(resp.completed()).isTrue();
        assertThat(resp.currentIndex()).isEqualTo(1);
        assertThat(s.getStatus()).isEqualTo("COMPLETED");
        verify(eventPublisher).publish(eq("zpy.interview.completed"), eq("interview.completed"), any());
    }

    @Test
    void answer_sessionMissingOrCompleted_throws40044() {
        InterviewInvite invite = confirmedInvite();
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.answer(SEEKER_UID, INVITE_ID, new AnswerRequest(0, "x", false)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40044));

        InterviewSession completed = session(item(0, "q", "专业能力"));
        completed.setStatus("COMPLETED");
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(completed));
        assertThatThrownBy(() -> service.answer(SEEKER_UID, INVITE_ID, new AnswerRequest(0, "x", false)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40044));
        verifyNoInteractions(lazyExpiryService, aiInterviewClient);
    }

    @Test
    void answer_expiredInvite_throws40042() {
        InterviewInvite invite = confirmedInvite();
        InterviewSession s = session(item(0, "q", "专业能力"));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(s));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(true);

        assertThatThrownBy(() -> service.answer(SEEKER_UID, INVITE_ID, new AnswerRequest(0, "x", false)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40042));
        verifyNoInteractions(aiInterviewClient, applicationRepository);
        verify(sessionRepository, never()).save(any(InterviewSession.class));
    }

    @Test
    void answer_invalidPayloads_throw10002() {
        InterviewInvite invite = confirmedInvite();
        InterviewSession s = session(item(0, "q", "专业能力"));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(s));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);

        assertThatThrownBy(() -> service.answer(SEEKER_UID, INVITE_ID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.answer(SEEKER_UID, INVITE_ID, new AnswerRequest(null, "x", false)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.answer(SEEKER_UID, INVITE_ID, new AnswerRequest(0, "   ", false)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.answer(SEEKER_UID, INVITE_ID,
                new AnswerRequest(0, "a".repeat(5001), false)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.answer(SEEKER_UID, INVITE_ID, new AnswerRequest(1, "回答", false)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(aiInterviewClient, applicationRepository);
        verify(sessionRepository, never()).save(any(InterviewSession.class));
    }

    @Test
    void answer_followupWithoutPendingFollowup_throws40044() {
        InterviewInvite invite = confirmedInvite();
        InterviewSession s = session(item(0, "q", "专业能力"));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(s));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);

        assertThatThrownBy(() -> service.answer(SEEKER_UID, INVITE_ID, new AnswerRequest(0, "回答", true)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40044));

        InterviewSessionItem first = item(0, "q", "专业能力");
        first.setAnswer("已答");
        first.setFollowupQuestion("追问");
        first.setFollowupAnswer("已答追问");
        InterviewSession s2 = session(first);
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(s2));
        assertThatThrownBy(() -> service.answer(SEEKER_UID, INVITE_ID, new AnswerRequest(0, "回答", true)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40044));
    }

    @Test
    void answer_mainQuestionAlreadyAnswered_throws40044() {
        InterviewInvite invite = confirmedInvite();
        InterviewSessionItem first = item(0, "q", "专业能力");
        first.setAnswer("已答");
        first.setFollowupQuestion("追问");
        InterviewSession s = session(first);
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(s));
        when(lazyExpiryService.expireInviteIfDue(invite)).thenReturn(false);

        assertThatThrownBy(() -> service.answer(SEEKER_UID, INVITE_ID, new AnswerRequest(0, "重复作答", false)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40044));
        verifyNoInteractions(aiInterviewClient);
    }

    @Test
    void answer_otherSeeker_throws20003() {
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(confirmedInvite()));

        assertThatThrownBy(() -> service.answer(OTHER_UID, INVITE_ID, new AnswerRequest(0, "x", false)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(sessionRepository);
    }

    // ------------------------------------------------------------------
    // transcribe
    // ------------------------------------------------------------------

    @Test
    void transcribe_disallowedType_throws60001() {
        InterviewInvite invite = confirmedInvite();
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        MockMultipartFile file = new MockMultipartFile("file", "note.txt", "text/plain",
                "hello".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.transcribe(SEEKER_UID, INVITE_ID, file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60001));
        verifyNoInteractions(s3StorageClient, aiInterviewClient, sessionRepository);
    }

    @Test
    void transcribe_tooLarge_throws60005() {
        InterviewInvite invite = confirmedInvite();
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        byte[] big = new byte[(int) (InterviewRoomService.MAX_AUDIO_SIZE_BYTES + 1)];
        MockMultipartFile file = new MockMultipartFile("file", "a.wav", "audio/wav", big);

        assertThatThrownBy(() -> service.transcribe(SEEKER_UID, INVITE_ID, file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60005));
        verifyNoInteractions(s3StorageClient, aiInterviewClient);
    }

    @Test
    void transcribe_missingFile_throws10001() {
        InterviewInvite invite = confirmedInvite();
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));

        assertThatThrownBy(() -> service.transcribe(SEEKER_UID, INVITE_ID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
    }

    @Test
    void transcribe_asrUnavailable_throws50002EvenWhenInterviewCompleted() {
        InterviewInvite invite = invite("COMPLETED", true, OffsetDateTime.now().minusDays(1));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        byte[] wav = "RIFF0000WAVEfmt".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "audio.wav", "audio/wav", wav);
        when(aiInterviewClient.transcribe(any(byte[].class), eq("audio.wav"), eq("audio/wav")))
                .thenThrow(new BizException(CommonErrorCode.ASR_FAILED));

        assertThatThrownBy(() -> service.transcribe(SEEKER_UID, INVITE_ID, file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(50002));
        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(s3StorageClient).put(keyCaptor.capture(), any(byte[].class), eq("audio/wav"));
        assertThat(keyCaptor.getValue()).startsWith("interview/audio/" + INVITE_ID + "/").endsWith(".wav");
    }

    @Test
    void transcribe_success_returnsTextAndAudioKeyAndRecordsAudioKeyOnCurrentItem() {
        InterviewInvite invite = confirmedInvite();
        InterviewSession s = session(item(0, "q0", "专业能力"), item(1, "q1", "经验匹配"));
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        when(sessionRepository.findByInviteId(INVITE_ID)).thenReturn(Optional.of(s));
        byte[] wav = "RIFF0000WAVEfmt".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "answer.wav", "audio/wav", wav);
        when(aiInterviewClient.transcribe(any(byte[].class), eq("audio.wav"), eq("audio/wav"))).thenReturn("这是转写文本");

        TranscribeResponse resp = service.transcribe(SEEKER_UID, INVITE_ID, file);

        assertThat(resp.text()).isEqualTo("这是转写文本");
        assertThat(resp.audioKey()).startsWith("interview/audio/" + INVITE_ID + "/").endsWith(".wav");
        verify(s3StorageClient).put(eq(resp.audioKey()), any(byte[].class), eq("audio/wav"));
        assertThat(s.getItems().get(0).getAudioKeys()).containsExactly(resp.audioKey());
        verify(sessionRepository).save(s);
    }

    @Test
    void transcribe_s3Failure_doesNotBlockAndStillReturnsText() {
        InterviewInvite invite = confirmedInvite();
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(invite));
        byte[] wav = "RIFF0000WAVEfmt".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "answer.wav", "audio/wav", wav);
        org.mockito.Mockito.doThrow(new RuntimeException("s3 down"))
                .when(s3StorageClient).put(anyString(), any(byte[].class), anyString());
        when(aiInterviewClient.transcribe(any(byte[].class), eq("audio.wav"), eq("audio/wav"))).thenReturn("转写成功");

        TranscribeResponse resp = service.transcribe(SEEKER_UID, INVITE_ID, file);

        assertThat(resp.text()).isEqualTo("转写成功");
        assertThat(resp.audioKey()).isNull();
        verifyNoInteractions(sessionRepository);
    }

    @Test
    void transcribe_otherSeeker_throws20003() {
        when(inviteRepository.findById(INVITE_ID)).thenReturn(Optional.of(confirmedInvite()));
        MockMultipartFile file = new MockMultipartFile("file", "answer.wav", "audio/wav", new byte[]{1, 2, 3});

        assertThatThrownBy(() -> service.transcribe(OTHER_UID, INVITE_ID, file))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(s3StorageClient, aiInterviewClient);
    }
}
