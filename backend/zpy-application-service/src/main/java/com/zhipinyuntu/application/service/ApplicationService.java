package com.zhipinyuntu.application.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.application.client.CompanyClient;
import com.zhipinyuntu.application.client.JobClient;
import com.zhipinyuntu.application.client.JobSnapshot;
import com.zhipinyuntu.application.client.ResumeClient;
import com.zhipinyuntu.application.domain.Application;
import com.zhipinyuntu.application.domain.ApplicationStatuses;
import com.zhipinyuntu.application.dto.ApplicationHrDetail;
import com.zhipinyuntu.application.dto.ApplicationHrListItem;
import com.zhipinyuntu.application.dto.ApplicationSeekerDetail;
import com.zhipinyuntu.application.dto.ApplicationSeekerListItem;
import com.zhipinyuntu.application.dto.ApplicationTimelineItem;
import com.zhipinyuntu.application.dto.ApplyRequest;
import com.zhipinyuntu.application.dto.LatestInviteSummary;
import com.zhipinyuntu.application.dto.MatchResultRequest;
import com.zhipinyuntu.application.dto.MatchResultResponse;
import com.zhipinyuntu.application.dto.MatchStatusRequest;
import com.zhipinyuntu.application.dto.MatchStatusResponse;
import com.zhipinyuntu.application.dto.OfferSummary;
import com.zhipinyuntu.application.dto.RejectRequest;
import com.zhipinyuntu.application.error.ApplicationErrorCode;
import com.zhipinyuntu.application.event.ApplicationSubmittedPayload;
import com.zhipinyuntu.application.domain.Conversation;
import com.zhipinyuntu.application.domain.InterviewInvite;
import com.zhipinyuntu.application.domain.Offer;
import com.zhipinyuntu.application.repository.ApplicationRepository;
import com.zhipinyuntu.application.repository.ConversationRepository;
import com.zhipinyuntu.application.repository.InterviewInviteRepository;
import com.zhipinyuntu.application.repository.OfferRepository;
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

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 投递业务（M1_CONTRACTS §6）。
 *
 * <ul>
 *   <li>投递（SEEKER）：job 快照校验（40010/40002）→ 转发求职者 Token 取简历（41001/20003）→
 *       唯一约束防重（40001）→ 落库 SUBMITTED/PENDING + 快照 + timeline → 事务提交后发 Kafka
 *       {@code zpy.application.submitted}、通知 HR（APPLICATION_NEW）、best-effort apply-count；</li>
 *   <li>本人列表（不含评分）、详情（SEEKER 本人不含评分 / HR 本企业含评分与理由，越权 20003）；
 *       详情附 {@code conversationId / latestInvite / offer} 摘要（M2_CONTRACTS §1.5，读取时执行懒过期）；</li>
 *   <li>HR 列表（本企业，默认 {@code match_score DESC NULLS LAST, created_at DESC}）；</li>
 *   <li>HR 标记不合适（M2_CONTRACTS §1.5：允许状态扩展为 TO_REVIEW/CHATTING/INVITED/INTERVIEWING/
 *       INTERVIEW_DONE/OFFER_EXPIRED/DECLINED，存在 PENDING/CONFIRMED 邀约同步置 WITHDRAWN；状态守卫 40003，通知求职者）；</li>
 *   <li>内部接口 match-status / match-result（状态守卫：仅 SUBMITTED/MATCHING 才推进 TO_REVIEW 并写，
 *       timeline；终态不覆盖，幂等）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class ApplicationService {

    private static final Logger log = LoggerFactory.getLogger(ApplicationService.class);

    /** Kafka topic：投递成功事件（DEV_STANDARDS §6.3 / M1_CONTRACTS §6 ⑤）。 */
    public static final String TOPIC_APPLICATION_SUBMITTED = "zpy.application.submitted";
    /** Kafka eventType。 */
    public static final String EVENT_TYPE_APPLICATION_SUBMITTED = "application.submitted";
    /** 站内信类型：HR 收到新投递。 */
    public static final String NOTIFY_TYPE_APPLICATION_NEW = "APPLICATION_NEW";
    /** 站内信类型：求职者投递状态更新。 */
    public static final String NOTIFY_TYPE_APPLICATION_STATUS = "APPLICATION_STATUS";
    /** 职位状态：仅 PUBLISHED 可投递。 */
    public static final String JOB_STATUS_PUBLISHED = "PUBLISHED";

    /** 允许 HR 标记不合适的状态（M1_CONTRACTS §6 + M2_CONTRACTS §1.5 扩展）。 */
    private static final Set<String> REJECTABLE_STATUSES = Set.of(
            ApplicationStatuses.TO_REVIEW, ApplicationStatuses.CHATTING, ApplicationStatuses.INVITED,
            ApplicationStatuses.INTERVIEWING, ApplicationStatuses.INTERVIEW_DONE,
            ApplicationStatuses.OFFER_EXPIRED, ApplicationStatuses.DECLINED);
    /** 全部合法投递状态（用于 HR 列表 status 过滤参数校验）。 */
    private static final Set<String> ALL_STATUSES = Set.of(
            ApplicationStatuses.SUBMITTED, ApplicationStatuses.MATCHING, ApplicationStatuses.TO_REVIEW,
            ApplicationStatuses.CHATTING, ApplicationStatuses.INVITED, ApplicationStatuses.INTERVIEWING,
            ApplicationStatuses.INTERVIEW_DONE, ApplicationStatuses.OFFER_SENT, ApplicationStatuses.ACCEPTED,
            ApplicationStatuses.DECLINED, ApplicationStatuses.OFFER_EXPIRED, ApplicationStatuses.REJECTED);

    private final ApplicationRepository applicationRepository;
    private final TimelineRepository timelineRepository;
    private final JobClient jobClient;
    private final ResumeClient resumeClient;
    private final CompanyClient companyClient;
    private final EventPublisher eventPublisher;
    private final ConversationRepository conversationRepository;
    private final InterviewInviteRepository inviteRepository;
    private final OfferRepository offerRepository;
    private final LazyExpiryService lazyExpiryService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public ApplicationService(ApplicationRepository applicationRepository,
                              TimelineRepository timelineRepository,
                              JobClient jobClient,
                              ResumeClient resumeClient,
                              CompanyClient companyClient,
                              EventPublisher eventPublisher,
                              ConversationRepository conversationRepository,
                              InterviewInviteRepository inviteRepository,
                              OfferRepository offerRepository,
                              LazyExpiryService lazyExpiryService,
                              ObjectMapper objectMapper,
                              PlatformTransactionManager transactionManager) {
        this.applicationRepository = applicationRepository;
        this.timelineRepository = timelineRepository;
        this.jobClient = jobClient;
        this.resumeClient = resumeClient;
        this.companyClient = companyClient;
        this.eventPublisher = eventPublisher;
        this.conversationRepository = conversationRepository;
        this.inviteRepository = inviteRepository;
        this.offerRepository = offerRepository;
        this.lazyExpiryService = lazyExpiryService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------
    // 求职者
    // ------------------------------------------------------------------

    /**
     * 投递简历（SEEKER）：M1_CONTRACTS §6 POST /api/application/applications。
     */
    public ApplicationHrDetail create(long seekerUid, String authorization, ApplyRequest request) {
        if (request == null || request.jobId() == null || request.resumeId() == null
                || request.resumeId().isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "缺少必填参数: jobId/resumeId");
        }
        long jobId = request.jobId();
        String resumeId = request.resumeId().trim();

        // ① job-service 职位快照（内部接口）：不存在 40010、非 PUBLISHED → 40002
        JobSnapshot job = jobClient.getJob(jobId);
        if (!JOB_STATUS_PUBLISHED.equals(job.status())) {
            throw new BizException(CommonErrorCode.JOB_OFFLINE);
        }
        // ② resume-service 取简历（转发求职者 Authorization）：不存在 41001 / 非本人 20003
        JsonNode resume = resumeClient.getResume(resumeId, authorization);
        String snapshotJson = writeJson(resume, CommonErrorCode.PARAM_INVALID, "简历快照序列化失败");

        // ③ + ④ 落库（唯一约束防重 40001）+ timeline(→SUBMITTED, USER)，同一本地事务
        long applicationId = transactionTemplate.execute(status -> {
            Optional<Long> inserted = applicationRepository.insert(
                    job.id(), job.companyId(), seekerUid, resumeId, snapshotJson, job.title(), job.companyName());
            if (inserted.isEmpty()) {
                throw new BizException(CommonErrorCode.APPLICATION_DUPLICATED);
            }
            long id = inserted.get();
            timelineRepository.insert(id, null, ApplicationStatuses.SUBMITTED,
                    ApplicationStatuses.OPERATOR_USER, seekerUid, null);
            return id;
        });

        // ⑤ 发 Kafka zpy.application.submitted；⑥ 通知 HR；⑦ best-effort apply-count（事务提交后 best-effort）
        ApplicationSubmittedPayload payload = new ApplicationSubmittedPayload(
                applicationId,
                seekerUid,
                new ApplicationSubmittedPayload.SubmittedJob(
                        job.id(), job.title(), job.companyName(), job.description(), job.profile(),
                        job.city(), job.category(), job.workType(), job.salaryMin(), job.salaryMax(),
                        job.salaryNegotiable(), job.experience(), job.education(), job.hrUserId()),
                resume);
        publishSubmitted(payload, applicationId);
        Long hrUserId = job.hrUserId();
        if (hrUserId != null && hrUserId > 0) {
            notifyQuietly(() -> eventPublisher.notifyUser(hrUserId, NOTIFY_TYPE_APPLICATION_NEW,
                    "收到新的投递", "有候选人投递了《" + job.title() + "》"),
                    "APPLICATION_NEW", hrUserId, applicationId);
        } else {
            log.warn("职位快照缺少 hrUserId，跳过 HR 新投递通知 jobId={} applicationId={}", jobId, applicationId);
        }
        try {
            jobClient.incrementApplyCount(job.id());
        } catch (RuntimeException ex) {
            log.warn("apply-count 调用失败（忽略） jobId={}: {}", job.id(), ex.toString());
        }

        Application created = applicationRepository.findById(applicationId)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.APPLICATION_NOT_FOUND));
        return toHrDetail(created, timelineRepository.findByApplicationId(applicationId), DetailExtras.EMPTY);
    }

    /**
     * 本人投递分页列表（SEEKER；不返回评分字段，D8）。
     */
    public PageResult<ApplicationSeekerListItem> listMine(long seekerUid, int pageParam, int pageSizeParam) {
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        long total = applicationRepository.countMine(seekerUid);
        List<ApplicationSeekerListItem> items = total == 0
                ? List.of()
                : applicationRepository.findMine(seekerUid, pageSize, (long) (page - 1) * pageSize).stream()
                .map(a -> new ApplicationSeekerListItem(a.id(), a.jobId(), a.jobTitle(), a.companyName(),
                        a.status(), a.matchStatus(), a.createdAt(), a.updatedAt()))
                .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    // ------------------------------------------------------------------
    // 详情（SEEKER 本人 / HR 本企业）
    // ------------------------------------------------------------------

    /**
     * 投递详情：不存在 40030；SEEKER 本人返回不含评分与理由的视图；HR 本企业返回含评分与理由的视图；
     * 越权 / 其他角色 20003。
     *
     * <p>M2_CONTRACTS §1.5：附 {@code conversationId / latestInvite / offer} 摘要；读取最新邀约 / Offer 时执行懒过期
     * （可能联动投递状态，过期后重新读取投递与时间线）。</p>
     */
    public Object getDetail(long uid, String role, String authorization, long id) {
        Application app = applicationRepository.findById(id)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.APPLICATION_NOT_FOUND));
        boolean isSeeker = "SEEKER".equals(role);
        boolean isHr = "HR".equals(role);
        if (!isSeeker && !isHr) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (isSeeker) {
            if (app.seekerUserId() != uid) {
                throw new BizException(CommonErrorCode.FORBIDDEN);
            }
        } else {
            Long companyId = companyClient.getCompanyId(authorization);
            if (companyId == null || app.companyId() != companyId) {
                throw new BizException(CommonErrorCode.FORBIDDEN);
            }
        }
        DetailExtras extras = loadExtrasWithLazyExpiry(app);
        Application fresh = extras.appStatusChanged()
                ? applicationRepository.findById(id).orElse(app) : app;
        List<ApplicationTimelineItem> timeline = timelineRepository.findByApplicationId(id);
        return isSeeker ? toSeekerDetail(fresh, timeline, extras) : toHrDetail(fresh, timeline, extras);
    }

    // ------------------------------------------------------------------
    // HR
    // ------------------------------------------------------------------

    /**
     * 本企业投递候选人分页列表（HR）：默认排序 {@code match_score DESC NULLS LAST, created_at DESC}。
     */
    public PageResult<ApplicationHrListItem> listForHr(long hrUid, String authorization, Long jobId,
                                                       String statusParam, int pageParam, int pageSizeParam) {
        String status = normalizeStatusFilter(statusParam);
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 20);
        Long companyId = companyClient.getCompanyId(authorization);
        if (companyId == null) {
            return PageResult.of(0, page, pageSize, List.of());
        }
        long total = applicationRepository.countByCompany(companyId, jobId, status);
        List<ApplicationHrListItem> items = total == 0
                ? List.of()
                : applicationRepository.findByCompany(companyId, jobId, status, pageSize,
                        (long) (page - 1) * pageSize).stream()
                .map(a -> new ApplicationHrListItem(a.id(), a.jobId(), a.jobTitle(), a.seekerUserId(),
                        a.seekerName(), a.status(), a.matchStatus(), a.matchScore(), a.createdAt(), a.updatedAt()))
                .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * HR 标记不合适；不存在 40030，非本企业 20003；允许状态 TO_REVIEW / CHATTING / INTERVIEW_DONE，否则 40003；
     * 成功后写 timeline 并通知求职者。
     */
    public ApplicationHrDetail reject(long hrUid, String authorization, long id, RejectRequest request) {
        Application app = applicationRepository.findById(id)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.APPLICATION_NOT_FOUND));
        Long companyId = companyClient.getCompanyId(authorization);
        if (companyId == null || app.companyId() != companyId) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        String remark = request == null || request.remark() == null || request.remark().isBlank()
                ? null : request.remark().trim();
        Application updated = transactionTemplate.execute(status -> {
            Application locked = applicationRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.APPLICATION_NOT_FOUND));
            if (!REJECTABLE_STATUSES.contains(locked.status())) {
                log.warn("非法状态流转（reject） applicationId={} status={}", id, locked.status());
                throw new BizException(CommonErrorCode.INVALID_STATE_TRANSITION);
            }
            int rows = applicationRepository.updateStatus(id, locked.status(), ApplicationStatuses.REJECTED);
            if (rows == 0) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            // M2_CONTRACTS §1.5：存在 PENDING / CONFIRMED 邀约时同步置 WITHDRAWN
            int withdrawn = inviteRepository.withdrawPendingOrConfirmed(id);
            if (withdrawn > 0) {
                log.info("投递被标记不合适，同步撤回邀约 applicationId={} withdrawn={}", id, withdrawn);
            }
            timelineRepository.insert(id, locked.status(), ApplicationStatuses.REJECTED,
                    ApplicationStatuses.OPERATOR_HR, hrUid, remark);
            return applicationRepository.findById(id).orElse(locked);
        });
        String jobTitle = updated == null || updated.jobTitle() == null ? "" : updated.jobTitle();
        notifyQuietly(() -> eventPublisher.notifyUser(app.seekerUserId(), NOTIFY_TYPE_APPLICATION_STATUS,
                "投递状态更新", "您投递的《" + jobTitle + "》暂不合适"), "APPLICATION_STATUS", app.seekerUserId(), id);
        Application after = applicationRepository.findById(id).orElse(updated);
        DetailExtras extras = loadExtrasWithLazyExpiry(after);
        Application fresh = extras.appStatusChanged()
                ? applicationRepository.findById(id).orElse(after) : after;
        return toHrDetail(fresh, timelineRepository.findByApplicationId(id), extras);
    }

    // ------------------------------------------------------------------
    // 内部接口（hub-service 调用）
    // ------------------------------------------------------------------

    /**
     * 匹配评估开始（内部）：当前 SUBMITTED → MATCHING、match_status=RUNNING、timeline(SYSTEM)；
     * 幂等（已在 MATCHING 或之后的状态不再变更）；不存在 40030。
     */
    public MatchStatusResponse matchStatus(long id, MatchStatusRequest request) {
        if (request == null || request.status() == null
                || !ApplicationStatuses.MATCH_RUNNING.equals(request.status().trim())) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "status 仅支持 RUNNING");
        }
        return transactionTemplate.execute(status -> {
            Application app = applicationRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.APPLICATION_NOT_FOUND));
            if (ApplicationStatuses.SUBMITTED.equals(app.status())) {
                int rows = applicationRepository.updateMatchRunning(id, ApplicationStatuses.SUBMITTED);
                if (rows == 0) {
                    throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
                }
                timelineRepository.insert(id, ApplicationStatuses.SUBMITTED, ApplicationStatuses.MATCHING,
                        ApplicationStatuses.OPERATOR_SYSTEM, null, "进入匹配评估");
                return new MatchStatusResponse(id, ApplicationStatuses.MATCHING, ApplicationStatuses.MATCH_RUNNING);
            }
            return new MatchStatusResponse(id, app.status(), app.matchStatus());
        });
    }

    /**
     * 匹配评估结果回写（内部）：M1_CONTRACTS §6。
     *
     * <ul>
     *   <li>不存在 40030；</li>
     *   <li>成功：写 match_score / match_dimensions / match_reason、match_status=DONE；</li>
     *   <li>失败：match_status=FAILED（也置 TO_REVIEW）；</li>
     *   <li>仅当当前 status ∈ {SUBMITTED, MATCHING} 时才 → TO_REVIEW 并写 timeline（终态不覆盖，幂等）。</li>
     * </ul>
     */
    public MatchResultResponse matchResult(long id, MatchResultRequest request) {
        if (request == null || request.success() == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "success 不能为空");
        }
        boolean success = request.success();
        if (success && (request.score() == null || request.score() < 0 || request.score() > 100)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "score 需为 0-100 的整数");
        }
        String dimensionsJson = null;
        if (success && request.dimensions() != null) {
            dimensionsJson = writeJson(objectMapper.valueToTree(request.dimensions()),
                    CommonErrorCode.PARAM_INVALID, "dimensions 格式不合法");
        }
        final String dimsJson = dimensionsJson;
        return transactionTemplate.execute(status -> {
            Application app = applicationRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.APPLICATION_NOT_FOUND));
            boolean advance = ApplicationStatuses.SUBMITTED.equals(app.status())
                    || ApplicationStatuses.MATCHING.equals(app.status());
            String newMatchStatus;
            Integer newScore;
            if (success) {
                applicationRepository.updateMatchDone(id, request.score(), dimsJson, request.reason());
                newMatchStatus = ApplicationStatuses.MATCH_DONE;
                newScore = request.score();
            } else {
                applicationRepository.updateMatchFailed(id);
                newMatchStatus = ApplicationStatuses.MATCH_FAILED;
                newScore = app.matchScore();
            }
            String newStatus = app.status();
            if (advance) {
                int rows = applicationRepository.advanceToReview(id, app.status());
                if (rows == 0) {
                    throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
                }
                String remark = success ? "匹配评估完成" : "匹配评估失败";
                timelineRepository.insert(id, app.status(), ApplicationStatuses.TO_REVIEW,
                        ApplicationStatuses.OPERATOR_SYSTEM, null, remark);
                newStatus = ApplicationStatuses.TO_REVIEW;
            } else {
                log.info("匹配结果回写时投递已处于终态/非评估态，仅更新匹配字段不推进状态 applicationId={} status={}",
                        id, app.status());
            }
            return new MatchResultResponse(id, newStatus, newScore, newMatchStatus);
        });
    }

    // ------------------------------------------------------------------
    // 内部辅助
    // ------------------------------------------------------------------

    private void publishSubmitted(ApplicationSubmittedPayload payload, long applicationId) {
        try {
            eventPublisher.publish(TOPIC_APPLICATION_SUBMITTED, EVENT_TYPE_APPLICATION_SUBMITTED, payload);
        } catch (RuntimeException ex) {
            log.error("发送投递成功事件失败 applicationId={}: {}", applicationId, ex.toString());
        }
    }

    private void notifyQuietly(Runnable notifyAction, String type, long userId, long applicationId) {
        try {
            notifyAction.run();
        } catch (RuntimeException ex) {
            log.error("发送站内信通知失败 type={} userId={} applicationId={}: {}", type, userId, applicationId,
                    ex.toString());
        }
    }

    private static String normalizeStatusFilter(String statusParam) {
        if (statusParam == null || statusParam.isBlank()) {
            return null;
        }
        String status = statusParam.trim();
        if (!ALL_STATUSES.contains(status)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "status 参数不合法");
        }
        return status;
    }

    private String writeJson(JsonNode node, CommonErrorCode errorCode, String message) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException ex) {
            throw new BizException(errorCode, message);
        }
    }

    /**
     * 加载详情附加摘要（conversationId / latestInvite / offer），读取时对最新邀约与 Offer 执行懒过期。
     *
     * @return 摘要与「投递状态是否因懒过期而变化」标记
     */
    private DetailExtras loadExtrasWithLazyExpiry(Application app) {
        boolean statusChanged = false;
        Long conversationId = conversationRepository.findByApplicationId(app.id())
                .map(Conversation::id)
                .orElse(null);
        InterviewInvite latestInvite = inviteRepository.findLatestByApplicationId(app.id()).orElse(null);
        if (latestInvite != null && lazyExpiryService.expireInviteIfDue(latestInvite)) {
            statusChanged = true;
            latestInvite = inviteRepository.findLatestByApplicationId(app.id()).orElse(latestInvite);
        }
        Offer offer = offerRepository.findByApplicationId(app.id()).orElse(null);
        if (offer != null && lazyExpiryService.expireOfferIfDue(offer)) {
            statusChanged = true;
            offer = offerRepository.findByApplicationId(app.id()).orElse(offer);
        }
        LatestInviteSummary inviteSummary = latestInvite == null ? null : new LatestInviteSummary(
                latestInvite.id(), latestInvite.status(), latestInvite.confirmDeadline(),
                latestInvite.answerDeadline(), latestInvite.questionsReady(), latestInvite.reportReady(),
                latestInvite.note(), latestInvite.focus());
        OfferSummary offerSummary = offer == null ? null : new OfferSummary(
                offer.id(), offer.position(), offer.status(), offer.validUntil());
        return new DetailExtras(conversationId, inviteSummary, offerSummary, statusChanged);
    }

    private static ApplicationSeekerDetail toSeekerDetail(Application app, List<ApplicationTimelineItem> timeline,
                                                          DetailExtras extras) {
        DetailExtras safe = extras == null ? DetailExtras.EMPTY : extras;
        return new ApplicationSeekerDetail(
                app.id(), app.jobId(), app.jobTitle(), app.companyName(), app.status(), app.matchStatus(),
                app.resumeSnapshot(), timeline == null ? List.of() : timeline,
                safe.conversationId(), safe.latestInvite(), safe.offer(),
                app.createdAt(), app.updatedAt());
    }

    private static ApplicationHrDetail toHrDetail(Application app, List<ApplicationTimelineItem> timeline,
                                                  DetailExtras extras) {
        DetailExtras safe = extras == null ? DetailExtras.EMPTY : extras;
        return new ApplicationHrDetail(
                app.id(), app.jobId(), app.jobTitle(), app.companyName(), app.seekerUserId(), app.seekerName(),
                app.status(), app.matchStatus(), app.resumeSnapshot(), timeline == null ? List.of() : timeline,
                app.matchScore(), app.matchDimensions(), app.matchReason(),
                safe.conversationId(), safe.latestInvite(), safe.offer(),
                app.createdAt(), app.updatedAt());
    }

    /**
     * 详情附加摘要（M2_CONTRACTS §1.5）。
     *
     * @param conversationId   会话 id（可空）
     * @param latestInvite     最新邀约摘要（可空）
     * @param offer            Offer 摘要（可空）
     * @param appStatusChanged 懒过期是否可能改变了投递状态
     */
    private record DetailExtras(Long conversationId, LatestInviteSummary latestInvite, OfferSummary offer,
                                boolean appStatusChanged) {
        static final DetailExtras EMPTY = new DetailExtras(null, null, null, false);
    }
}
