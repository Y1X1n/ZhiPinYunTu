package com.zhipinyuntu.application.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.application.client.CompanyClient;
import com.zhipinyuntu.application.client.JobClient;
import com.zhipinyuntu.application.client.JobSnapshot;
import com.zhipinyuntu.application.domain.Application;
import com.zhipinyuntu.application.domain.ApplicationStatuses;
import com.zhipinyuntu.application.domain.InterviewInvite;
import com.zhipinyuntu.application.domain.InterviewSession;
import com.zhipinyuntu.application.domain.InterviewSessionItem;
import com.zhipinyuntu.application.dto.InviteCreateRequest;
import com.zhipinyuntu.application.dto.InviteHrListItem;
import com.zhipinyuntu.application.dto.InviteHrView;
import com.zhipinyuntu.application.dto.InviteSeekerListItem;
import com.zhipinyuntu.application.dto.InviteSeekerView;
import com.zhipinyuntu.application.dto.QuestionsPutRequest;
import com.zhipinyuntu.application.dto.QuestionsPutResponse;
import com.zhipinyuntu.application.dto.ReportPostRequest;
import com.zhipinyuntu.application.dto.ReportPostResponse;
import com.zhipinyuntu.application.dto.SessionItemView;
import com.zhipinyuntu.application.dto.SessionProgress;
import com.zhipinyuntu.application.error.ApplicationErrorCode;
import com.zhipinyuntu.application.event.InterviewConfirmedPayload;
import com.zhipinyuntu.application.repository.ApplicationRepository;
import com.zhipinyuntu.application.repository.InterviewInviteRepository;
import com.zhipinyuntu.application.repository.InterviewSessionRepository;
import com.zhipinyuntu.application.repository.TimelineRepository;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.result.PageResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 面试邀约业务（M2_CONTRACTS §1.2）。
 *
 * <ul>
 *   <li>HR 发起邀约（状态守卫 40003；默认 / 校验截止时间 10002；PENDING + 投递 →INVITED + timeline + 通知候选人）；</li>
 *   <li>HR 本企业邀约列表 / 求职者本人邀约列表（先做懒过期）；</li>
 *   <li>详情（SEEKER 视角不含 report / 评分，D8；HR 视角含 seekerName / sessionProgress / report）；</li>
 *   <li>候选人确认（PENDING 守卫 40041；已过确认截止 → EXPIRED + 投递 INVITED→CHATTING + 40042；发 Kafka
 *       {@code zpy.interview.confirmed} + 通知 HR）；候选人拒绝（DECLINED + 投递 INVITED→CHATTING + 通知 HR）；</li>
 *   <li>HR 撤回邀约（M6_CONTRACTS §1：本企业；仅 PENDING/CONFIRMED 且投递非 INTERVIEWING，否则 40041；置 WITHDRAWN +
 *       投递 INVITED→CHATTING + timeline + 通知候选人 INVITE_WITHDRAWN）；</li>
 *   <li>内部接口：回写 questions（仅 CONFIRMED 生效）/ 回写 report（写 Mongo + report_ready + timeline + 通知双方，幂等）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class InterviewInviteService {

    private static final Logger log = LoggerFactory.getLogger(InterviewInviteService.class);

    /** Kafka topic：面试邀约确认（hub-service 出题）。 */
    public static final String TOPIC_INTERVIEW_CONFIRMED = "zpy.interview.confirmed";
    /** Kafka eventType。 */
    public static final String EVENT_TYPE_INTERVIEW_CONFIRMED = "interview.confirmed";

    /** 站内信类型。 */
    public static final String NOTIFY_INTERVIEW_INVITE = "INTERVIEW_INVITE";
    public static final String NOTIFY_INVITE_CONFIRMED = "INVITE_CONFIRMED";
    public static final String NOTIFY_INVITE_DECLINED = "INVITE_DECLINED";
    public static final String NOTIFY_INTERVIEW_REPORT = "INTERVIEW_REPORT";
    public static final String NOTIFY_INTERVIEW_DONE = "INTERVIEW_DONE";
    /** M6_CONTRACTS §1：HR 撤回面试邀约通知候选人。 */
    public static final String NOTIFY_INVITE_WITHDRAWN = "INVITE_WITHDRAWN";

    /** HR 撤回邀约时间线备注（M6_CONTRACTS §1）。 */
    public static final String REMARK_INVITE_WITHDRAWN = "HR 撤回面试邀约";

    /** 可撤回的邀约状态（M6_CONTRACTS §1）。 */
    private static final Set<String> WITHDRAWABLE_INVITE_STATUSES = Set.of(
            ApplicationStatuses.INVITE_PENDING, ApplicationStatuses.INVITE_CONFIRMED);

    /** 全部合法邀约状态（列表 status 过滤校验）。 */
    private static final Set<String> ALL_INVITE_STATUSES = Set.of(
            ApplicationStatuses.INVITE_PENDING, ApplicationStatuses.INVITE_CONFIRMED,
            ApplicationStatuses.INVITE_DECLINED, ApplicationStatuses.INVITE_COMPLETED,
            ApplicationStatuses.INVITE_EXPIRED, ApplicationStatuses.INVITE_WITHDRAWN);
    /** 允许重新发起邀约的最新邀约状态。 */
    private static final Set<String> REINVITABLE_LATEST_STATUSES = Set.of(
            ApplicationStatuses.INVITE_DECLINED, ApplicationStatuses.INVITE_EXPIRED,
            ApplicationStatuses.INVITE_WITHDRAWN);

    private static final DateTimeFormatter DEADLINE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ApplicationRepository applicationRepository;
    private final TimelineRepository timelineRepository;
    private final InterviewInviteRepository inviteRepository;
    private final InterviewSessionRepository sessionRepository;
    private final CompanyClient companyClient;
    private final JobClient jobClient;
    private final EventPublisher eventPublisher;
    private final LazyExpiryService lazyExpiryService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public InterviewInviteService(ApplicationRepository applicationRepository,
                                  TimelineRepository timelineRepository,
                                  InterviewInviteRepository inviteRepository,
                                  InterviewSessionRepository sessionRepository,
                                  CompanyClient companyClient,
                                  JobClient jobClient,
                                  EventPublisher eventPublisher,
                                  LazyExpiryService lazyExpiryService,
                                  ObjectMapper objectMapper,
                                  PlatformTransactionManager transactionManager) {
        this.applicationRepository = applicationRepository;
        this.timelineRepository = timelineRepository;
        this.inviteRepository = inviteRepository;
        this.sessionRepository = sessionRepository;
        this.companyClient = companyClient;
        this.jobClient = jobClient;
        this.eventPublisher = eventPublisher;
        this.lazyExpiryService = lazyExpiryService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------
    // HR
    // ------------------------------------------------------------------

    /**
     * HR 发起面试邀约：投递须为 TO_REVIEW/CHATTING，或 INVITED 且最新邀约为 DECLINED/EXPIRED/WITHDRAWN（否则 40003）。
     */
    public InviteHrView create(long hrUid, String authorization, long applicationId, InviteCreateRequest request) {
        Application app = applicationRepository.findById(applicationId)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.APPLICATION_NOT_FOUND));
        Long companyId = companyClient.getCompanyId(authorization);
        if (companyId == null || app.companyId() != companyId) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        String note = trimToNull(request == null ? null : request.note());
        String focus = trimToNull(request == null ? null : request.focus());
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime confirmDeadline = request != null && request.confirmDeadline() != null
                ? request.confirmDeadline() : now.plusHours(72);
        OffsetDateTime answerDeadline;
        if (request != null && request.answerDeadline() != null) {
            answerDeadline = request.answerDeadline();
        } else {
            OffsetDateTime byNow = now.plusHours(120);
            OffsetDateTime byConfirm = confirmDeadline.plusHours(24);
            answerDeadline = byNow.isAfter(byConfirm) ? byNow : byConfirm;
        }
        if (!confirmDeadline.isAfter(now)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "confirmDeadline 必须晚于当前时间");
        }
        if (!answerDeadline.isAfter(confirmDeadline)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "answerDeadline 必须晚于 confirmDeadline");
        }
        // 若最新邀约已到期：先实际落库懒过期（CONFIRMED 过期会把投递退回 CHATTING），再进入状态守卫
        if (ApplicationStatuses.INVITED.equals(app.status())) {
            inviteRepository.findLatestByApplicationId(applicationId)
                    .ifPresent(lazyExpiryService::expireInviteIfDue);
        }
        String finalNote = note;
        String finalFocus = focus;
        CreateOutcome outcome = transactionTemplate.execute(status -> {
            Application locked = applicationRepository.findByIdForUpdate(applicationId)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.APPLICATION_NOT_FOUND));
            String currentStatus = locked.status();
            boolean allowed;
            if (ApplicationStatuses.TO_REVIEW.equals(currentStatus)
                    || ApplicationStatuses.CHATTING.equals(currentStatus)) {
                allowed = true;
            } else if (ApplicationStatuses.INVITED.equals(currentStatus)) {
                InterviewInvite latest = inviteRepository.findLatestByApplicationId(applicationId).orElse(null);
                allowed = latest != null && REINVITABLE_LATEST_STATUSES.contains(latest.status());
            } else {
                allowed = false;
            }
            if (!allowed) {
                log.warn("当前投递状态不可发起面试邀约 applicationId={} status={}", applicationId, currentStatus);
                throw new BizException(CommonErrorCode.INVALID_STATE_TRANSITION, "当前投递状态不可发起面试邀约");
            }
            long inviteId = inviteRepository.insert(applicationId, locked.jobId(), locked.companyId(),
                    locked.seekerUserId(), hrUid, finalNote, finalFocus, confirmDeadline, answerDeadline);
            int rows = applicationRepository.updateStatus(applicationId, currentStatus, ApplicationStatuses.INVITED);
            if (rows == 0) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            timelineRepository.insert(applicationId, currentStatus, ApplicationStatuses.INVITED,
                    ApplicationStatuses.OPERATOR_HR, hrUid, "HR 发送面试邀约");
            InterviewInvite created = inviteRepository.findById(inviteId)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
            return new CreateOutcome(created, locked);
        });
        InterviewInvite invite = outcome.invite();
        String jobTitle = safeTitle(outcome.app());
        notifyQuietly(invite.seekerUserId(), NOTIFY_INTERVIEW_INVITE, "收到面试邀约",
                "《" + jobTitle + "》邀请您参加 AI 面试，请在 " + DEADLINE_FORMATTER.format(confirmDeadline) + " 前确认");
        return toHrView(invite, outcome.app(), null);
    }

    /**
     * 本企业邀约列表（HR）：先做懒过期，再按状态筛选分页查询。
     */
    public PageResult<InviteHrListItem> listForHr(long hrUid, String authorization, String statusParam,
                                                  int pageParam, int pageSizeParam) {
        String status = normalizeStatusFilter(statusParam);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        Long companyId = companyClient.getCompanyId(authorization);
        if (companyId == null) {
            return PageResult.of(0, page, pageSize, List.of());
        }
        lazyExpiryService.expireDueInvitesForCompany(companyId);
        long total = inviteRepository.countByCompany(companyId, status);
        List<InviteHrListItem> items = total == 0
                ? List.of()
                : inviteRepository.findByCompany(companyId, status, pageSize, (long) (page - 1) * pageSize).stream()
                .map(row -> new InviteHrListItem(row.id(), row.applicationId(), row.jobId(), row.jobTitle(),
                        row.seekerUserId(), row.seekerName(), row.status(), row.confirmDeadline(),
                        row.answerDeadline(), row.questionsReady(), row.reportReady(), row.createdAt()))
                .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    // ------------------------------------------------------------------
    // SEEKER
    // ------------------------------------------------------------------

    /**
     * 本人邀约列表（SEEKER）：先做懒过期；按 created_at DESC；不含 report / 评分（D8）。
     */
    public PageResult<InviteSeekerListItem> listMine(long seekerUid, int pageParam, int pageSizeParam) {
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        lazyExpiryService.expireDueInvitesForSeeker(seekerUid);
        long total = inviteRepository.countBySeeker(seekerUid);
        List<InviteSeekerListItem> items = total == 0
                ? List.of()
                : inviteRepository.findBySeeker(seekerUid, pageSize, (long) (page - 1) * pageSize).stream()
                .map(row -> new InviteSeekerListItem(row.id(), row.applicationId(), row.jobTitle(), row.companyName(),
                        row.status(), row.note(), row.focus(), row.confirmDeadline(), row.answerDeadline(),
                        row.questionsReady(), row.reportReady(), row.createdAt()))
                .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    // ------------------------------------------------------------------
    // 详情（SEEKER 本人 / HR 本企业）
    // ------------------------------------------------------------------

    /**
     * 邀约详情：不存在 40040；SEEKER 本人（不含 report / 评分，D8）/ HR 本企业（含 seekerName、sessionProgress、
     * reportReady=true 时附 report 与会话明细）；越权 20003。
     */
    public Object detail(long uid, String role, String authorization, long id) {
        InterviewInvite invite = inviteRepository.findById(id)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
        boolean isSeeker = "SEEKER".equals(role);
        boolean isHr = "HR".equals(role);
        if (!isSeeker && !isHr) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (isSeeker) {
            if (invite.seekerUserId() != uid) {
                throw new BizException(CommonErrorCode.FORBIDDEN);
            }
            InterviewInvite fresh = refreshAfterLazyExpire(invite);
            Application app = applicationRepository.findById(fresh.applicationId()).orElse(null);
            return toSeekerView(fresh, app);
        }
        requireHrCompany(invite, authorization);
        InterviewInvite fresh = refreshAfterLazyExpire(invite);
        Application app = applicationRepository.findById(fresh.applicationId()).orElse(null);
        InterviewSession session = sessionRepository.findByInviteId(fresh.id()).orElse(null);
        return toHrView(fresh, app, session);
    }

    /**
     * HR 归属校验辅助（M8_CONTRACTS §7 录音回放复用）：邀约不存在 40040；HR 无企业或非邀约所属企业 20003。
     */
    public InterviewInvite requireHrCompanyInvite(long inviteId, String authorization) {
        InterviewInvite invite = inviteRepository.findById(inviteId)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
        requireHrCompany(invite, authorization);
        return invite;
    }

    /**
     * 校验 HR 自己的公司 id 与邀约所属企业一致（companyClient 转发 HR Authorization 取 mine）；否则 20003。
     */
    void requireHrCompany(InterviewInvite invite, String authorization) {
        Long companyId = companyClient.getCompanyId(authorization);
        if (companyId == null || invite.companyId() != companyId) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
    }

    // ------------------------------------------------------------------
    // 候选人确认 / 拒绝
    // ------------------------------------------------------------------

    /**
     * 候选人确认邀约：仅 PENDING（否则 40041）；已过确认截止 → 置 EXPIRED、投递 INVITED→CHATTING、返回 40042；
     * 置 CONFIRMED；通知 HR（INVITE_CONFIRMED）；发 Kafka {@code zpy.interview.confirmed}。
     */
    public InviteSeekerView confirm(long seekerUid, long id) {
        InterviewInvite invite = inviteRepository.findById(id)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
        if (invite.seekerUserId() != seekerUid) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (lazyExpiryService.expireInviteForConfirm(invite)) {
            throw new BizException(ApplicationErrorCode.INVITE_EXPIRED);
        }
        ConfirmOutcome outcome = transactionTemplate.execute(status -> {
            InterviewInvite locked = inviteRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
            if (!ApplicationStatuses.INVITE_PENDING.equals(locked.status())) {
                log.warn("邀约非 PENDING 不可确认 inviteId={} status={}", id, locked.status());
                throw new BizException(ApplicationErrorCode.INVITE_STATE_INVALID);
            }
            if (locked.confirmDeadline() != null && OffsetDateTime.now().isAfter(locked.confirmDeadline())) {
                return ConfirmOutcome.expired(locked);
            }
            int rows = inviteRepository.updateStatus(id, ApplicationStatuses.INVITE_PENDING,
                    ApplicationStatuses.INVITE_CONFIRMED);
            if (rows == 0) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            return ConfirmOutcome.confirmed(locked);
        });
        if (outcome.expired) {
            // 并发边界：事务内判定已过期 → 提交栏已过期落库后返回 40042
            lazyExpiryService.expireInviteForConfirm(invite);
            throw new BizException(ApplicationErrorCode.INVITE_EXPIRED);
        }
        InterviewInvite confirmed = inviteRepository.findById(id).orElse(invite);
        Application app = applicationRepository.findById(confirmed.applicationId()).orElse(null);
        String jobTitle = safeTitle(app);
        notifyQuietly(confirmed.hrUserId(), NOTIFY_INVITE_CONFIRMED, "候选人已确认面试邀约",
                "《" + jobTitle + "》候选人已确认参加面试");
        publishConfirmedQuietly(confirmed, app, jobTitle);
        return toSeekerView(confirmed, app);
    }

    /**
     * 候选人拒绝邀约：仅 PENDING（否则 40041；已过确认截止按过期处理返回 40042）；置 DECLINED；
     * 投递 INVITED→CHATTING + timeline；通知 HR（INVITE_DECLINED）。
     */
    public InviteSeekerView decline(long seekerUid, long id) {
        InterviewInvite invite = inviteRepository.findById(id)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
        if (invite.seekerUserId() != seekerUid) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (lazyExpiryService.expireInviteIfDue(invite)) {
            throw new BizException(ApplicationErrorCode.INVITE_EXPIRED);
        }
        DeclineOutcome outcome = transactionTemplate.execute(status -> {
            InterviewInvite locked = inviteRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
            if (ApplicationStatuses.INVITE_PENDING.equals(locked.status())
                    && locked.confirmDeadline() != null
                    && OffsetDateTime.now().isAfter(locked.confirmDeadline())) {
                return DeclineOutcome.expired(locked);
            }
            if (!ApplicationStatuses.INVITE_PENDING.equals(locked.status())) {
                log.warn("邀约非 PENDING 不可拒绝 inviteId={} status={}", id, locked.status());
                throw new BizException(ApplicationErrorCode.INVITE_STATE_INVALID);
            }
            int rows = inviteRepository.updateStatus(id, ApplicationStatuses.INVITE_PENDING,
                    ApplicationStatuses.INVITE_DECLINED);
            if (rows == 0) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            Application app = applicationRepository.findByIdForUpdate(locked.applicationId()).orElse(null);
            if (app != null && ApplicationStatuses.INVITED.equals(app.status())) {
                if (applicationRepository.updateStatus(app.id(), ApplicationStatuses.INVITED,
                        ApplicationStatuses.CHATTING) > 0) {
                    timelineRepository.insert(app.id(), ApplicationStatuses.INVITED, ApplicationStatuses.CHATTING,
                            ApplicationStatuses.OPERATOR_USER, seekerUid, "候选人拒绝面试邀约");
                }
            }
            return DeclineOutcome.declined(locked, app);
        });
        if (outcome.expired) {
            lazyExpiryService.expireInviteIfDue(invite);
            throw new BizException(ApplicationErrorCode.INVITE_EXPIRED);
        }
        InterviewInvite declined = inviteRepository.findById(id).orElse(invite);
        Application app = applicationRepository.findById(declined.applicationId()).orElse(outcome.app);
        String jobTitle = safeTitle(app);
        notifyQuietly(declined.hrUserId(), NOTIFY_INVITE_DECLINED, "候选人拒绝了面试邀约",
                "《" + jobTitle + "》候选人拒绝了面试邀约");
        return toSeekerView(declined, app);
    }

    // ------------------------------------------------------------------
    // HR 撤回邀约（M6_CONTRACTS §1）
    // ------------------------------------------------------------------

    /**
     * HR 撤回面试邀约（本企业）：不存在 40040；非本企业 20003；仅 {@code PENDING / CONFIRMED} 且投递非
     * {@code INTERVIEWING} 可撤回（其他情况含已 WITHDRAWN 再调一律 40041）；置 {@code WITHDRAWN}；
     * 投递 {@code INVITED → CHATTING} + timeline(remark {@code HR 撤回面试邀约})；
     * 通知候选人（{@code INVITE_WITHDRAWN}）。
     */
    public InviteHrView withdraw(long hrUid, String authorization, long id) {
        InterviewInvite invite = requireHrCompanyInvite(id, authorization);
        // 已过截止时间的邀约先落库懒过期（随后状态守卫按 40041 拒绝撤回）
        lazyExpiryService.expireInviteIfDue(invite);
        WithdrawOutcome outcome = transactionTemplate.execute(status -> {
            InterviewInvite locked = inviteRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
            if (!WITHDRAWABLE_INVITE_STATUSES.contains(locked.status())) {
                log.warn("邀约非 PENDING/CONFIRMED 不可撤回 inviteId={} status={}", id, locked.status());
                throw new BizException(ApplicationErrorCode.INVITE_STATE_INVALID);
            }
            Application app = applicationRepository.findByIdForUpdate(locked.applicationId()).orElse(null);
            if (app != null && ApplicationStatuses.INTERVIEWING.equals(app.status())) {
                log.warn("投递已进入面试中，不可撤回邀约 inviteId={} applicationId={}", id, app.id());
                throw new BizException(ApplicationErrorCode.INVITE_STATE_INVALID);
            }
            int rows = inviteRepository.updateStatus(id, locked.status(), ApplicationStatuses.INVITE_WITHDRAWN);
            if (rows == 0) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            if (app != null && ApplicationStatuses.INVITED.equals(app.status())) {
                if (applicationRepository.updateStatus(app.id(), ApplicationStatuses.INVITED,
                        ApplicationStatuses.CHATTING) > 0) {
                    timelineRepository.insert(app.id(), ApplicationStatuses.INVITED,
                            ApplicationStatuses.CHATTING, ApplicationStatuses.OPERATOR_HR, hrUid,
                            REMARK_INVITE_WITHDRAWN);
                }
            }
            return new WithdrawOutcome(locked, app);
        });
        InterviewInvite withdrawn = inviteRepository.findById(id).orElse(invite);
        Application app = applicationRepository.findById(withdrawn.applicationId()).orElse(outcome.app());
        String jobTitle = safeTitle(app);
        notifyQuietly(withdrawn.seekerUserId(), NOTIFY_INVITE_WITHDRAWN, "面试邀约已撤回",
                "《" + jobTitle + "》的面试邀约已被企业撤回");
        InterviewSession session = sessionRepository.findByInviteId(withdrawn.id()).orElse(null);
        return toHrView(withdrawn, app, session);
    }

    // ------------------------------------------------------------------
    // 内部接口（hub-service 调用）
    // ------------------------------------------------------------------

    /**
     * 内部：回写 AI 出题结果（仅当邀约仍 CONFIRMED 时生效；其他状态幂等返回成功不写入）。
     */
    public QuestionsPutResponse putQuestions(long id, QuestionsPutRequest request) {
        if (request == null || request.questions() == null || !request.questions().isArray()
                || request.questions().isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "questions 需为非空数组");
        }
        InterviewInvite invite = inviteRepository.findById(id)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
        if (!ApplicationStatuses.INVITE_CONFIRMED.equals(invite.status())) {
            log.info("邀约非 CONFIRMED，忽略题目回写 inviteId={} status={}", id, invite.status());
            return new QuestionsPutResponse(id, invite.questionsReady());
        }
        if (lazyExpiryService.expireInviteIfDue(invite)) {
            InterviewInvite current = inviteRepository.findById(id).orElse(invite);
            log.info("邀约已过期，忽略题目回写 inviteId={} status={}", id, current.status());
            return new QuestionsPutResponse(id, current.questionsReady());
        }
        String json = writeJson(request.questions());
        int rows = inviteRepository.updateQuestions(id, json, ApplicationStatuses.INVITE_CONFIRMED);
        if (rows > 0) {
            log.info("面试题已回写 inviteId={} count={}", id, request.questions().size());
            return new QuestionsPutResponse(id, true);
        }
        InterviewInvite current = inviteRepository.findById(id).orElse(invite);
        return new QuestionsPutResponse(id, current.questionsReady());
    }

    /**
     * 内部：回写面试评估报告（幂等）。
     *
     * <p>写 Mongo 会话文档 {@code report / itemScores}（无文档时创建最小文档）→ 置 {@code report_ready=true} →
     * 若投递处于 INTERVIEW_DONE 追加 timeline(remark {@code 面试评估报告已生成}) → 通知 HR（INTERVIEW_REPORT）
     * 与候选人（INTERVIEW_DONE）。</p>
     */
    public ReportPostResponse postReport(long id, ReportPostRequest request) {
        if (request == null || request.report() == null || !request.report().isObject()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "report 需为 JSON 对象");
        }
        if (request.itemScores() != null && !request.itemScores().isArray()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "itemScores 需为数组");
        }
        InterviewInvite invite = inviteRepository.findById(id)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
        Map<String, Object> reportMap = convertReport(request.report());
        List<Map<String, Object>> itemScores = convertItemScores(request.itemScores());
        // 1) 写 Mongo 会话文档（report / itemScores；无文档时创建最小文档）
        saveSessionReport(invite, reportMap, itemScores);
        // 2) PG：report_ready=true（幂等）；首次就绪且投递 INTERVIEW_DONE 时追加 timeline
        ReportOutcome outcome = transactionTemplate.execute(status -> {
            InterviewInvite locked = inviteRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.INVITE_NOT_FOUND));
            boolean first = !locked.reportReady();
            if (first) {
                inviteRepository.markReportReady(id);
                Application app = applicationRepository.findById(locked.applicationId()).orElse(null);
                if (app != null && ApplicationStatuses.INTERVIEW_DONE.equals(app.status())) {
                    timelineRepository.insert(app.id(), ApplicationStatuses.INTERVIEW_DONE,
                            ApplicationStatuses.INTERVIEW_DONE, ApplicationStatuses.OPERATOR_SYSTEM, null,
                            "面试评估报告已生成");
                }
            }
            return new ReportOutcome(locked, first);
        });
        if (outcome.first) {
            Application app = applicationRepository.findById(invite.applicationId()).orElse(null);
            String jobTitle = safeTitle(app);
            notifyQuietly(invite.hrUserId(), NOTIFY_INTERVIEW_REPORT, "AI 面试评估报告已生成",
                    "《" + jobTitle + "》候选人面试报告已生成，请查看");
            notifyQuietly(invite.seekerUserId(), NOTIFY_INTERVIEW_DONE, "面试已完成",
                    "您已完成《" + jobTitle + "》AI 面试，请等待企业评估");
        }
        return new ReportPostResponse(id, true);
    }

    // ------------------------------------------------------------------
    // 内部辅助
    // ------------------------------------------------------------------

    private InterviewInvite refreshAfterLazyExpire(InterviewInvite invite) {
        if (lazyExpiryService.expireInviteIfDue(invite)) {
            return inviteRepository.findById(invite.id()).orElse(invite);
        }
        return invite;
    }

    private void saveSessionReport(InterviewInvite invite, Map<String, Object> reportMap,
                                   List<Map<String, Object>> itemScores) {
        InterviewSession session = sessionRepository.findByInviteId(invite.id()).orElse(null);
        if (session == null) {
            session = new InterviewSession();
            session.setId(String.valueOf(invite.id()));
            session.setInviteId(invite.id());
            session.setApplicationId(invite.applicationId());
            session.setStatus(ApplicationStatuses.SESSION_COMPLETED);
            session.setItems(new ArrayList<>());
            session.setCurrentIndex(0);
            String nowText = OffsetDateTime.now().toString();
            session.setStartedAt(nowText);
            session.setCompletedAt(nowText);
            session.setItemScores(new ArrayList<>());
        }
        session.setReport(reportMap);
        session.setItemScores(itemScores);
        sessionRepository.save(session);
    }

    private void publishConfirmedQuietly(InterviewInvite invite, Application app, String jobTitle) {
        try {
            InterviewConfirmedPayload.ConfirmedJob job = buildConfirmedJob(invite.jobId(), jobTitle);
            JsonNode resume = app != null && app.resumeSnapshot() != null
                    ? app.resumeSnapshot() : objectMapper.createObjectNode();
            InterviewConfirmedPayload payload = new InterviewConfirmedPayload(invite.id(), invite.applicationId(),
                    job, resume, invite.focus());
            eventPublisher.publish(TOPIC_INTERVIEW_CONFIRMED, EVENT_TYPE_INTERVIEW_CONFIRMED, payload);
        } catch (RuntimeException ex) {
            log.error("发送面试确认事件失败 inviteId={}: {}", invite.id(), ex.toString());
        }
    }

    private InterviewConfirmedPayload.ConfirmedJob buildConfirmedJob(long jobId, String fallbackTitle) {
        try {
            JobSnapshot job = jobClient.getJob(jobId);
            if (job != null) {
                return new InterviewConfirmedPayload.ConfirmedJob(
                        job.title() == null || job.title().isBlank() ? fallbackTitle : job.title(),
                        job.description(), job.profile(), job.city(), job.category(), job.experience(),
                        job.education());
            }
        } catch (RuntimeException ex) {
            log.warn("获取职位快照失败，出题事件仅使用职位标题 jobId={}: {}", jobId, ex.toString());
        }
        return new InterviewConfirmedPayload.ConfirmedJob(fallbackTitle, null, null, null, null, null, null);
    }

    private void notifyQuietly(long userId, String type, String title, String content) {
        try {
            eventPublisher.notifyUser(userId, type, title, content);
        } catch (RuntimeException ex) {
            log.error("发送站内信通知失败 type={} userId={}: {}", type, userId, ex.toString());
        }
    }

    private String writeJson(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "questions 序列化失败");
        }
    }

    private Map<String, Object> convertReport(JsonNode report) {
        return objectMapper.convertValue(report, new TypeReference<Map<String, Object>>() {
        });
    }

    private List<Map<String, Object>> convertItemScores(JsonNode itemScores) {
        if (itemScores == null || itemScores.isNull()) {
            return new ArrayList<>();
        }
        List<Map<String, Object>> list = objectMapper.convertValue(itemScores,
                new TypeReference<List<Map<String, Object>>>() {
                });
        return list == null ? new ArrayList<>() : new ArrayList<>(list);
    }

    private static String normalizeStatusFilter(String statusParam) {
        if (statusParam == null || statusParam.isBlank()) {
            return null;
        }
        String status = statusParam.trim();
        if (!ALL_INVITE_STATUSES.contains(status)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "status 参数不合法");
        }
        return status;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String safeTitle(Application app) {
        return app == null || app.jobTitle() == null ? "" : app.jobTitle();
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

    private static InviteSeekerView toSeekerView(InterviewInvite invite, Application app) {
        return new InviteSeekerView(
                invite.id(), invite.applicationId(),
                app == null ? null : app.jobTitle(),
                app == null ? null : app.companyName(),
                invite.status(), invite.note(), invite.focus(),
                invite.confirmDeadline(), invite.answerDeadline(),
                invite.questionsReady(), invite.reportReady(),
                invite.createdAt(), invite.updatedAt());
    }

    private static InviteHrView toHrView(InterviewInvite invite, Application app, InterviewSession session) {
        SessionProgress progress = null;
        Map<String, Object> report = null;
        List<SessionItemView> items = null;
        List<Map<String, Object>> itemScores = null;
        if (session != null) {
            List<InterviewSessionItem> sessionItems = session.getItems() == null ? List.of() : session.getItems();
            progress = new SessionProgress(countAnswered(sessionItems), sessionItems.size(),
                    parseTime(session.getCompletedAt()));
            if (invite.reportReady()) {
                report = session.getReport();
                items = sessionItems.stream()
                        .map(i -> SessionItemView.of(i.getIndex(), i.getQuestion(), i.getDimension(), i.getAnswer(),
                                i.getFollowupQuestion(), i.getFollowupAnswer()))
                        .toList();
                itemScores = session.getItemScores();
            }
        }
        return new InviteHrView(
                invite.id(), invite.applicationId(), invite.jobId(),
                app == null ? null : app.jobTitle(),
                app == null ? null : app.companyName(),
                invite.seekerUserId(),
                app == null ? null : app.seekerName(),
                invite.status(), invite.note(), invite.focus(),
                invite.confirmDeadline(), invite.answerDeadline(),
                invite.questionsReady(), invite.reportReady(),
                invite.createdAt(), invite.updatedAt(),
                progress, report, items, itemScores);
    }

    private record CreateOutcome(InterviewInvite invite, Application app) {
    }

    private record ConfirmOutcome(boolean expired) {
        static ConfirmOutcome expired(InterviewInvite ignored) {
            return new ConfirmOutcome(true);
        }

        static ConfirmOutcome confirmed(InterviewInvite ignored) {
            return new ConfirmOutcome(false);
        }
    }

    private record DeclineOutcome(boolean expired, Application app) {
        static DeclineOutcome expired(InterviewInvite ignored) {
            return new DeclineOutcome(true, null);
        }

        static DeclineOutcome declined(InterviewInvite ignored, Application app) {
            return new DeclineOutcome(false, app);
        }
    }

    private record ReportOutcome(InterviewInvite invite, boolean first) {
    }

    private record WithdrawOutcome(InterviewInvite invite, Application app) {
    }
}
