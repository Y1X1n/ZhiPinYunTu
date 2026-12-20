package com.zhipinyuntu.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.application.client.AiInterviewClient;
import com.zhipinyuntu.application.client.AiInterviewClient.FollowupDecision;
import com.zhipinyuntu.application.domain.Application;
import com.zhipinyuntu.application.domain.ApplicationStatuses;
import com.zhipinyuntu.application.domain.InterviewInvite;
import com.zhipinyuntu.application.domain.InterviewSession;
import com.zhipinyuntu.application.domain.InterviewSessionItem;
import com.zhipinyuntu.application.dto.AnswerRequest;
import com.zhipinyuntu.application.dto.AnswerResponse;
import com.zhipinyuntu.application.dto.CurrentQuestionView;
import com.zhipinyuntu.application.dto.SessionView;
import com.zhipinyuntu.application.dto.TranscribeResponse;
import com.zhipinyuntu.application.error.ApplicationErrorCode;
import com.zhipinyuntu.application.event.InterviewCompletedPayload;
import com.zhipinyuntu.application.repository.ApplicationRepository;
import com.zhipinyuntu.application.repository.InterviewInviteRepository;
import com.zhipinyuntu.application.repository.InterviewSessionRepository;
import com.zhipinyuntu.application.repository.TimelineRepository;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.storage.S3StorageClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * AI 面试作答（面试房间）业务（M2_CONTRACTS §1.3；会话文档在 Mongo {@code interview_sessions}）。
 *
 * <ul>
 *   <li>start：校验 CONFIRMED / 截止 / 题目就绪（40043）；建或复用 Mongo 会话文档；投递
 *       INVITED→INTERVIEWING + timeline；返回会话视图（幂等，COMPLETED 允许返回已完成视图）；</li>
 *   <li>session：无会话 40044 / 已过期 40042 / 状态异常 40041；返回当前会话视图（不含评分 / 报告）；</li>
 *   <li>answers：主问题作答 → 调 AI 追问（超时 30s，失败降级 NEXT）→ FOLLOW_UP 或推进；追问作答 → 推进；
 *       完成时会话 COMPLETED、邀约 COMPLETED、投递 INTERVIEWING→INTERVIEW_DONE + timeline，发 Kafka
 *       {@code zpy.interview.completed}；</li>
 *   <li>transcribe：录音 ≤5MB（60001/60005 校验）→ 先 S3 留存（失败不阻塞）并记录 audioKeys → 转发 AI
 *       {@code /api/ai/voice/asr}（非 2xx / 超时 / 未配置 → 50002）→ 返回 {@code {text, audioKey}}。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class InterviewRoomService {

    private static final Logger log = LoggerFactory.getLogger(InterviewRoomService.class);

    /** Kafka topic：AI 面试完成（hub-service 逐题评分 + 报告）。 */
    public static final String TOPIC_INTERVIEW_COMPLETED = "zpy.interview.completed";
    /** Kafka eventType。 */
    public static final String EVENT_TYPE_INTERVIEW_COMPLETED = "interview.completed";

    /** 主问题 / 追问回答最大长度。 */
    public static final int MAX_ANSWER_LENGTH = 5000;
    /** 面试录音大小上限：5MB（M2_CONTRACTS §1.3）。 */
    public static final long MAX_AUDIO_SIZE_BYTES = 5L * 1024 * 1024;
    /** 面试录音 S3 key 前缀：interview/audio/{inviteId}/。 */
    public static final String AUDIO_KEY_PREFIX = "interview/audio/";

    private static final Map<String, String> AUDIO_TYPES = Map.of(
            "wav", "audio/wav",
            "webm", "audio/webm",
            "mp3", "audio/mpeg");

    private final ApplicationRepository applicationRepository;
    private final TimelineRepository timelineRepository;
    private final InterviewInviteRepository inviteRepository;
    private final InterviewSessionRepository sessionRepository;
    private final LazyExpiryService lazyExpiryService;
    private final AiInterviewClient aiInterviewClient;
    private final S3StorageClient s3StorageClient;
    private final EventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public InterviewRoomService(ApplicationRepository applicationRepository,
                                TimelineRepository timelineRepository,
                                InterviewInviteRepository inviteRepository,
                                InterviewSessionRepository sessionRepository,
                                LazyExpiryService lazyExpiryService,
                                AiInterviewClient aiInterviewClient,
                                S3StorageClient s3StorageClient,
                                EventPublisher eventPublisher,
                                ObjectMapper objectMapper,
                                PlatformTransactionManager transactionManager) {
        this.applicationRepository = applicationRepository;
        this.timelineRepository = timelineRepository;
        this.inviteRepository = inviteRepository;
        this.sessionRepository = sessionRepository;
        this.lazyExpiryService = lazyExpiryService;
        this.aiInterviewClient = aiInterviewClient;
        this.s3StorageClient = s3StorageClient;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------
    // start / session
    // ------------------------------------------------------------------

    /**
     * 进入 AI 面试房间（SEEKER 本人）：不存在 40040；EXPIRED → 40042；COMPLETED → 返回已完成视图；
     * 其他非 CONFIRMED → 40041；已过作答截止 → 懒过期 + 40042；questionsReady=false → 40043；
     * 投递 INVITED→INTERVIEWING + timeline；Mongo 会话不存在则创建（已存在幂等返回）。
     */
    public SessionView start(long seekerUid, long inviteId) {
        InterviewInvite invite = requireOwnedInvite(seekerUid, inviteId);
        if (lazyExpiryService.expireInviteIfDue(invite)) {
            invite = inviteRepository.findById(inviteId).orElse(invite);
        }
        if (ApplicationStatuses.INVITE_EXPIRED.equals(invite.status())) {
            throw new BizException(ApplicationErrorCode.INVITE_EXPIRED);
        }
        if (ApplicationStatuses.INVITE_COMPLETED.equals(invite.status())) {
            return completedOrMinimal(inviteId);
        }
        if (!ApplicationStatuses.INVITE_CONFIRMED.equals(invite.status())) {
            throw new BizException(ApplicationErrorCode.INVITE_STATE_INVALID);
        }
        if (!invite.questionsReady()) {
            throw new BizException(ApplicationErrorCode.INTERVIEW_NOT_READY);
        }
        final InterviewInvite currentInvite = invite;
        StartOutcome outcome = transactionTemplate.execute(status -> {
            InterviewInvite locked = inviteRepository.findByIdForUpdate(inviteId)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
            if (ApplicationStatuses.INVITE_EXPIRED.equals(locked.status())) {
                return StartOutcome.ofExpired();
            }
            if (ApplicationStatuses.INVITE_COMPLETED.equals(locked.status())) {
                return StartOutcome.ofCompleted();
            }
            if (!ApplicationStatuses.INVITE_CONFIRMED.equals(locked.status())) {
                throw new BizException(ApplicationErrorCode.INVITE_STATE_INVALID);
            }
            if (locked.answerDeadline() != null && OffsetDateTime.now().isAfter(locked.answerDeadline())) {
                return StartOutcome.ofExpired();
            }
            Application app = applicationRepository.findByIdForUpdate(locked.applicationId()).orElse(null);
            if (app != null && ApplicationStatuses.INVITED.equals(app.status())) {
                int rows = applicationRepository.updateStatus(app.id(), ApplicationStatuses.INVITED,
                        ApplicationStatuses.INTERVIEWING);
                if (rows == 0) {
                    throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
                }
                timelineRepository.insert(app.id(), ApplicationStatuses.INVITED, ApplicationStatuses.INTERVIEWING,
                        ApplicationStatuses.OPERATOR_USER, seekerUid, "候选人进入 AI 面试");
            }
            return StartOutcome.ofStarted();
        });
        if (outcome.expired) {
            lazyExpiryService.expireInviteIfDue(currentInvite);
            throw new BizException(ApplicationErrorCode.INVITE_EXPIRED);
        }
        if (outcome.completed) {
            return completedOrMinimal(inviteId);
        }
        InterviewSession session = sessionRepository.findByInviteId(inviteId).orElse(null);
        if (session == null) {
            session = initSession(currentInvite);
            sessionRepository.save(session);
        }
        if (ApplicationStatuses.SESSION_COMPLETED.equals(session.getStatus())) {
            return completedView(session);
        }
        return inProgressView(session);
    }

    /**
     * 查询当前面试会话视图（SEEKER 本人）：不存在邀约 40040；已过期 40042；无会话 40044；
     * 已完成返回已完成视图；会话非 IN_PROGRESS 40044；邀约非 CONFIRMED 40041。
     */
    public SessionView getSession(long seekerUid, long inviteId) {
        InterviewInvite invite = requireOwnedInvite(seekerUid, inviteId);
        if (lazyExpiryService.expireInviteIfDue(invite)) {
            invite = inviteRepository.findById(inviteId).orElse(invite);
        }
        if (ApplicationStatuses.INVITE_EXPIRED.equals(invite.status())) {
            throw new BizException(ApplicationErrorCode.INVITE_EXPIRED);
        }
        InterviewSession session = sessionRepository.findByInviteId(inviteId).orElse(null);
        if (session == null) {
            throw new BizException(ApplicationErrorCode.INTERVIEW_SESSION_STATE_INVALID);
        }
        if (ApplicationStatuses.SESSION_COMPLETED.equals(session.getStatus())) {
            return completedView(session);
        }
        if (!ApplicationStatuses.SESSION_IN_PROGRESS.equals(session.getStatus())) {
            throw new BizException(ApplicationErrorCode.INTERVIEW_SESSION_STATE_INVALID);
        }
        if (!ApplicationStatuses.INVITE_CONFIRMED.equals(invite.status())) {
            throw new BizException(ApplicationErrorCode.INVITE_STATE_INVALID);
        }
        return inProgressView(session);
    }

    // ------------------------------------------------------------------
    // answers
    // ------------------------------------------------------------------

    /**
     * 提交作答（SEEKER 本人）：body {@code {questionIndex, text, isFollowup?}}。
     */
    public AnswerResponse answer(long seekerUid, long inviteId, AnswerRequest request) {
        InterviewInvite invite = requireOwnedInvite(seekerUid, inviteId);
        InterviewSession session = sessionRepository.findByInviteId(inviteId).orElse(null);
        if (session == null || !ApplicationStatuses.SESSION_IN_PROGRESS.equals(session.getStatus())) {
            throw new BizException(ApplicationErrorCode.INTERVIEW_SESSION_STATE_INVALID);
        }
        // 邀约占时未过期：过期 → 懒过期 + 40042
        if (lazyExpiryService.expireInviteIfDue(invite)) {
            throw new BizException(ApplicationErrorCode.INVITE_EXPIRED);
        }
        if (ApplicationStatuses.INVITE_EXPIRED.equals(invite.status())) {
            throw new BizException(ApplicationErrorCode.INVITE_EXPIRED);
        }
        if (!ApplicationStatuses.INVITE_CONFIRMED.equals(invite.status())) {
            throw new BizException(ApplicationErrorCode.INVITE_STATE_INVALID);
        }
        if (request == null || request.questionIndex() == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "questionIndex 不能为空");
        }
        String text = request.text() == null ? "" : request.text().trim();
        if (text.isEmpty() || text.length() > MAX_ANSWER_LENGTH) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "回答内容需为 1-5000 字");
        }
        boolean isFollowup = Boolean.TRUE.equals(request.isFollowup());
        List<InterviewSessionItem> items = session.getItems() == null ? new ArrayList<>() : session.getItems();
        int total = items.size();
        int currentIndex = session.getCurrentIndex() == null ? 0 : session.getCurrentIndex();
        if (request.questionIndex() != currentIndex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "questionIndex 与当前题号不一致");
        }
        if (currentIndex < 0 || currentIndex >= total) {
            throw new BizException(ApplicationErrorCode.INTERVIEW_SESSION_STATE_INVALID);
        }
        InterviewSessionItem item = items.get(currentIndex);
        if (isFollowup) {
            if (isBlank(item.getFollowupQuestion()) || item.getFollowupAnswer() != null) {
                throw new BizException(ApplicationErrorCode.INTERVIEW_SESSION_STATE_INVALID, "当前无待作答的追问");
            }
            item.setFollowupAnswer(text);
            int nextIndex = currentIndex + 1;
            session.setCurrentIndex(nextIndex);
            return advance(session, invite, seekerUid, total, nextIndex);
        }
        if (item.getAnswer() != null) {
            throw new BizException(ApplicationErrorCode.INTERVIEW_SESSION_STATE_INVALID, "当前题主问题已作答，请回答追问");
        }
        item.setAnswer(text);
        // 调 AI 追问决策（超时 30s；失败 / 超时降级为 NEXT）
        FollowupDecision decision = null;
        try {
            decision = aiInterviewClient.followup(item.getQuestion(), text, jobTitleOf(invite.applicationId()),
                    buildHistory(items, currentIndex));
        } catch (RuntimeException ex) {
            log.warn("AI 追问决策失败，降级为 NEXT inviteId={} questionIndex={}: {}", inviteId, currentIndex,
                    ex.toString());
        }
        if (decision != null && "FOLLOW_UP".equals(decision.action()) && !isBlank(decision.followupQuestion())) {
            item.setFollowupQuestion(decision.followupQuestion().trim());
            sessionRepository.save(session);
            return AnswerResponse.followUp(item.getFollowupQuestion(), currentIndex, countAnswered(items), total);
        }
        int nextIndex = currentIndex + 1;
        session.setCurrentIndex(nextIndex);
        return advance(session, invite, seekerUid, total, nextIndex);
    }

    // ------------------------------------------------------------------
    // transcribe
    // ------------------------------------------------------------------

    /**
     * 录音转写（SEEKER 本人）：校验类型 / 大小（60001 / 60005）→ S3 留存（失败不阻塞）并记录 audioKeys →
     * 转发 AI `/api/ai/voice/asr`（非 2xx / 超时 / 未配置 → 50002）→ 返回 {@code {text, audioKey}}。
     */
    public TranscribeResponse transcribe(long seekerUid, long inviteId, MultipartFile file) {
        requireOwnedInvite(seekerUid, inviteId);
        if (file == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "缺少必填参数: file");
        }
        if (file.getSize() > MAX_AUDIO_SIZE_BYTES) {
            throw new BizException(ApplicationErrorCode.FILE_TOO_LARGE);
        }
        String originalName = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().trim();
        String ext = extension(originalName);
        String contentType = ext == null ? null : AUDIO_TYPES.get(ext);
        if (contentType == null) {
            throw new BizException(CommonErrorCode.FILE_TYPE_NOT_ALLOWED);
        }
        byte[] data;
        try {
            data = file.getBytes();
        } catch (IOException ex) {
            log.warn("读取上传录音失败 inviteId={}: {}", inviteId, ex.toString());
            throw new BizException(CommonErrorCode.PARAM_INVALID, "读取音频文件失败");
        }
        if (data.length > MAX_AUDIO_SIZE_BYTES) {
            throw new BizException(ApplicationErrorCode.FILE_TOO_LARGE);
        }
        if (data.length == 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "文件内容为空");
        }
        String audioKey = AUDIO_KEY_PREFIX + inviteId + "/" + UUID.randomUUID() + "." + ext;
        String storedKey = null;
        try {
            s3StorageClient.put(audioKey, data, contentType);
            storedKey = audioKey;
        } catch (RuntimeException ex) {
            log.warn("面试录音留存失败（忽略，不阻塞转写） inviteId={} key={}: {}", inviteId, audioKey, ex.toString());
        }
        if (storedKey != null) {
            recordAudioKeyQuietly(inviteId, storedKey);
        }
        String text = aiInterviewClient.transcribe(data, "audio." + ext, contentType);
        return new TranscribeResponse(text, storedKey);
    }

    // ------------------------------------------------------------------
    // 内部辅助
    // ------------------------------------------------------------------

    private InterviewInvite requireOwnedInvite(long seekerUid, long inviteId) {
        InterviewInvite invite = inviteRepository.findById(inviteId)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
        if (invite.seekerUserId() != seekerUid) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return invite;
    }

    private InterviewSession initSession(InterviewInvite invite) {
        List<InterviewSessionItem> items = buildItemsFromQuestions(invite.questionsJson());
        if (items.isEmpty()) {
            throw new BizException(ApplicationErrorCode.INTERVIEW_NOT_READY);
        }
        InterviewSession session = new InterviewSession();
        session.setId(String.valueOf(invite.id()));
        session.setInviteId(invite.id());
        session.setApplicationId(invite.applicationId());
        session.setStatus(ApplicationStatuses.SESSION_IN_PROGRESS);
        session.setItems(items);
        session.setCurrentIndex(0);
        session.setStartedAt(OffsetDateTime.now().toString());
        session.setCompletedAt(null);
        session.setItemScores(new ArrayList<>());
        session.setReport(null);
        return session;
    }

    private List<InterviewSessionItem> buildItemsFromQuestions(String questionsJson) {
        List<InterviewSessionItem> items = new ArrayList<>();
        if (questionsJson == null || questionsJson.isBlank()) {
            return items;
        }
        try {
            JsonNode root = objectMapper.readTree(questionsJson);
            if (root == null || !root.isArray()) {
                return items;
            }
            int position = 0;
            for (JsonNode node : root) {
                String text = node.path("text").asText("").trim();
                if (text.isEmpty()) {
                    position++;
                    continue;
                }
                int index = node.hasNonNull("index") && node.get("index").canConvertToInt()
                        ? node.get("index").asInt() : position;
                String dimension = node.path("dimension").asText("").trim();
                if (dimension.isEmpty()) {
                    dimension = "专业能力";
                }
                items.add(new InterviewSessionItem(index, text, dimension, null, null, null, new ArrayList<>()));
                position++;
            }
        } catch (Exception ex) {
            log.warn("解析邀约题目失败 inviteId={}: {}", questionsJson, ex.toString());
        }
        return items;
    }

    private AnswerResponse advance(InterviewSession session, InterviewInvite invite, long seekerUid, int total,
                                   int newIndex) {
        if (newIndex >= total) {
            return completeInterview(session, invite, seekerUid, total);
        }
        sessionRepository.save(session);
        List<InterviewSessionItem> items = session.getItems();
        InterviewSessionItem next = items.get(newIndex);
        int nextDisplayIndex = next.getIndex() == null ? newIndex : next.getIndex();
        CurrentQuestionView question = new CurrentQuestionView(nextDisplayIndex, next.getQuestion(),
                next.getDimension());
        return AnswerResponse.nextIncomplete(newIndex, countAnswered(items), total, question);
    }

    private AnswerResponse completeInterview(InterviewSession session, InterviewInvite invite, long seekerUid,
                                             int total) {
        session.setStatus(ApplicationStatuses.SESSION_COMPLETED);
        session.setCompletedAt(OffsetDateTime.now().toString());
        session.setCurrentIndex(total);
        sessionRepository.save(session);
        CompleteOutcome outcome = transactionTemplate.execute(status -> {
            boolean inviteCompleted = false;
            InterviewInvite locked = inviteRepository.findByIdForUpdate(invite.id()).orElse(null);
            if (locked != null && ApplicationStatuses.INVITE_CONFIRMED.equals(locked.status())) {
                inviteCompleted = inviteRepository.updateStatus(locked.id(), ApplicationStatuses.INVITE_CONFIRMED,
                        ApplicationStatuses.INVITE_COMPLETED) > 0;
            } else if (locked != null && ApplicationStatuses.INVITE_COMPLETED.equals(locked.status())) {
                inviteCompleted = true;
            }
            Application app = applicationRepository.findByIdForUpdate(invite.applicationId()).orElse(null);
            if (app != null && ApplicationStatuses.INTERVIEWING.equals(app.status())) {
                if (applicationRepository.updateStatus(app.id(), ApplicationStatuses.INTERVIEWING,
                        ApplicationStatuses.INTERVIEW_DONE) > 0) {
                    timelineRepository.insert(app.id(), ApplicationStatuses.INTERVIEWING,
                            ApplicationStatuses.INTERVIEW_DONE, ApplicationStatuses.OPERATOR_USER, seekerUid,
                            "AI 面试完成，等待评估");
                }
            }
            return new CompleteOutcome(inviteCompleted, app);
        });
        if (outcome != null && outcome.inviteCompleted) {
            publishCompletedQuietly(session, invite, outcome.app);
        }
        return AnswerResponse.completed(total, total);
    }

    private void publishCompletedQuietly(InterviewSession session, InterviewInvite invite, Application app) {
        try {
            List<InterviewCompletedPayload.CompletedItem> items = new ArrayList<>();
            if (session.getItems() != null) {
                for (InterviewSessionItem item : session.getItems()) {
                    items.add(new InterviewCompletedPayload.CompletedItem(
                            item.getIndex() == null ? 0 : item.getIndex(),
                            item.getQuestion(), item.getDimension(), item.getAnswer(),
                            blankToNull(item.getFollowupQuestion()), blankToNull(item.getFollowupAnswer())));
                }
            }
            String jobTitle = app == null || app.jobTitle() == null ? "" : app.jobTitle();
            JsonNode resume = app != null && app.resumeSnapshot() != null
                    ? app.resumeSnapshot() : objectMapper.createObjectNode();
            InterviewCompletedPayload payload = new InterviewCompletedPayload(invite.id(), invite.applicationId(),
                    new InterviewCompletedPayload.CompletedJob(jobTitle), resume, items);
            eventPublisher.publish(TOPIC_INTERVIEW_COMPLETED, EVENT_TYPE_INTERVIEW_COMPLETED, payload);
        } catch (RuntimeException ex) {
            log.error("发送面试完成事件失败 inviteId={}: {}", invite.id(), ex.toString());
        }
    }

    private void recordAudioKeyQuietly(long inviteId, String audioKey) {
        try {
            InterviewSession session = sessionRepository.findByInviteId(inviteId).orElse(null);
            if (session == null || !ApplicationStatuses.SESSION_IN_PROGRESS.equals(session.getStatus())) {
                return;
            }
            List<InterviewSessionItem> items = session.getItems();
            int index = session.getCurrentIndex() == null ? 0 : session.getCurrentIndex();
            if (items == null || index < 0 || index >= items.size()) {
                return;
            }
            InterviewSessionItem item = items.get(index);
            List<String> keys = item.getAudioKeys() == null
                    ? new ArrayList<>() : new ArrayList<>(item.getAudioKeys());
            keys.add(audioKey);
            item.setAudioKeys(keys);
            sessionRepository.save(session);
        } catch (RuntimeException ex) {
            log.warn("记录面试录音 audioKeys 失败（忽略） inviteId={}: {}", inviteId, ex.toString());
        }
    }

    private List<Map<String, String>> buildHistory(List<InterviewSessionItem> items, int currentIndex) {
        List<Map<String, String>> history = new ArrayList<>();
        for (int i = 0; i < currentIndex && i < items.size(); i++) {
            InterviewSessionItem prev = items.get(i);
            if (prev.getQuestion() != null && prev.getAnswer() != null) {
                Map<String, String> entry = new LinkedHashMap<>();
                entry.put("question", prev.getQuestion());
                entry.put("answer", prev.getAnswer());
                history.add(entry);
            }
        }
        return history;
    }

    private String jobTitleOf(long applicationId) {
        return applicationRepository.findById(applicationId).map(Application::jobTitle).orElse(null);
    }

    private SessionView completedOrMinimal(long inviteId) {
        InterviewSession session = sessionRepository.findByInviteId(inviteId).orElse(null);
        if (session != null && ApplicationStatuses.SESSION_COMPLETED.equals(session.getStatus())) {
            return completedView(session);
        }
        int total = session == null || session.getItems() == null ? 0 : session.getItems().size();
        OffsetDateTime completedAt = session == null ? null : parseTime(session.getCompletedAt());
        return SessionView.completed(inviteId, total, completedAt);
    }

    private SessionView completedView(InterviewSession session) {
        int total = session.getItems() == null ? 0 : session.getItems().size();
        long inviteId = session.getInviteId() != null ? session.getInviteId() : Long.parseLong(session.getId());
        return SessionView.completed(inviteId, total, parseTime(session.getCompletedAt()));
    }

    private SessionView inProgressView(InterviewSession session) {
        List<InterviewSessionItem> items = session.getItems() == null ? List.of() : session.getItems();
        int total = items.size();
        int currentIndex = session.getCurrentIndex() == null ? 0 : session.getCurrentIndex();
        CurrentQuestionView currentQuestion = null;
        if (currentIndex >= 0 && currentIndex < total) {
            InterviewSessionItem item = items.get(currentIndex);
            String followup = null;
            if (item.getAnswer() != null && !isBlank(item.getFollowupQuestion()) && item.getFollowupAnswer() == null) {
                followup = item.getFollowupQuestion();
            }
            currentQuestion = new CurrentQuestionView(
                    item.getIndex() == null ? currentIndex : item.getIndex(),
                    item.getQuestion(), item.getDimension(), followup);
        }
        long inviteId = session.getInviteId() != null ? session.getInviteId() : Long.parseLong(session.getId());
        return SessionView.inProgress(inviteId, total, currentIndex, countAnswered(items), currentQuestion);
    }

    private static int countAnswered(List<InterviewSessionItem> items) {
        int count = 0;
        for (InterviewSessionItem item : items) {
            if (item.getAnswer() != null && !item.getAnswer().isBlank()) {
                count++;
            }
        }
        return count;
    }

    private static OffsetDateTime parseTime(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String extension(String fileName) {
        int idx = fileName.lastIndexOf('.');
        if (idx < 0 || idx == fileName.length() - 1) {
            return null;
        }
        return fileName.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String blankToNull(String value) {
        return isBlank(value) ? null : value;
    }

    private record StartOutcome(boolean expired, boolean completed) {
        static StartOutcome ofExpired() {
            return new StartOutcome(true, false);
        }

        static StartOutcome ofCompleted() {
            return new StartOutcome(false, true);
        }

        static StartOutcome ofStarted() {
            return new StartOutcome(false, false);
        }
    }

    private record CompleteOutcome(boolean inviteCompleted, Application app) {
    }
}
