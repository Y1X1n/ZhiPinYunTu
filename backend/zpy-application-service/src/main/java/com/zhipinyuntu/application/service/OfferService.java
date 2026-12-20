package com.zhipinyuntu.application.service;

import com.zhipinyuntu.application.client.CompanyClient;
import com.zhipinyuntu.application.domain.Application;
import com.zhipinyuntu.application.domain.ApplicationStatuses;
import com.zhipinyuntu.application.domain.Offer;
import com.zhipinyuntu.application.dto.OfferCreateRequest;
import com.zhipinyuntu.application.dto.OfferHrListItem;
import com.zhipinyuntu.application.dto.OfferHrView;
import com.zhipinyuntu.application.dto.OfferSeekerView;
import com.zhipinyuntu.application.error.ApplicationErrorCode;
import com.zhipinyuntu.application.repository.ApplicationRepository;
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

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Offer 与入职结案业务（M2_CONTRACTS §1.4）。
 *
 * <ul>
 *   <li>HR 发放 / 重新发放 Offer：D9 规则（投递须为 INTERVIEW_DONE，否则 40046；或 OFFER_EXPIRED/DECLINED 允许
 *       重新发放；OFFER_SENT/ACCEPTED → 40003）；validUntil 须晚于当前时间（10002）；upsert offer + 投递
 *       →OFFER_SENT + timeline + 通知候选人 OFFER_SENT；</li>
 *   <li>SEEKER 本人 Offer 列表（懒过期）；HR 本企业 Offer 列表（懒过期）；详情（归属校验 20003，懒过期）；</li>
 *   <li>候选人接受 / 拒绝：仅 SENT（否则 40047）；已过期 → 懒过期 + 40048；置 ACCEPTED / DECLINED +
 *       投递终态 + timeline + 通知 HR。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class OfferService {

    private static final Logger log = LoggerFactory.getLogger(OfferService.class);

    /** 站内信类型（M2_CONTRACTS §1.4）。 */
    public static final String NOTIFY_OFFER_SENT = "OFFER_SENT";
    public static final String NOTIFY_OFFER_ACCEPTED = "OFFER_ACCEPTED";
    public static final String NOTIFY_OFFER_DECLINED = "OFFER_DECLINED";

    private static final DateTimeFormatter DEADLINE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ApplicationRepository applicationRepository;
    private final TimelineRepository timelineRepository;
    private final OfferRepository offerRepository;
    private final CompanyClient companyClient;
    private final EventPublisher eventPublisher;
    private final LazyExpiryService lazyExpiryService;
    private final TransactionTemplate transactionTemplate;

    public OfferService(ApplicationRepository applicationRepository,
                        TimelineRepository timelineRepository,
                        OfferRepository offerRepository,
                        CompanyClient companyClient,
                        EventPublisher eventPublisher,
                        LazyExpiryService lazyExpiryService,
                        PlatformTransactionManager transactionManager) {
        this.applicationRepository = applicationRepository;
        this.timelineRepository = timelineRepository;
        this.offerRepository = offerRepository;
        this.companyClient = companyClient;
        this.eventPublisher = eventPublisher;
        this.lazyExpiryService = lazyExpiryService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------
    // HR 发放
    // ------------------------------------------------------------------

    /**
     * 发放 / 重新发放 Offer（HR 本企业）：M2_CONTRACTS §1.4；D9 拦截 40046 / 状态非法 40003。
     */
    public OfferSeekerView create(long hrUid, String authorization, long applicationId, OfferCreateRequest request) {
        if (request == null || isBlank(request.position()) || isBlank(request.salaryDetail())
                || request.validUntil() == null) {
            throw new BizException(CommonErrorCode.PARAM_MISSING, "缺少必填参数: position/salaryDetail/validUntil");
        }
        Application app = applicationRepository.findById(applicationId)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.APPLICATION_NOT_FOUND));
        Long companyId = companyClient.getCompanyId(authorization);
        if (companyId == null || app.companyId() != companyId) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        OffsetDateTime now = OffsetDateTime.now();
        if (!request.validUntil().isAfter(now)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "validUntil 必须晚于当前时间");
        }
        String position = request.position().trim();
        String salaryDetail = request.salaryDetail().trim();
        String remark = trimToNull(request.remark());
        String workLocation = trimToNull(request.workLocation());
        // 若已有过期未回应的 Offer：先实际落库懒过期（OFFER_SENT → OFFER_EXPIRED），允许重新发放
        if (ApplicationStatuses.OFFER_SENT.equals(app.status())) {
            offerRepository.findByApplicationId(applicationId).ifPresent(lazyExpiryService::expireOfferIfDue);
        }
        Offer saved = transactionTemplate.execute(status -> {
            Application locked = applicationRepository.findByIdForUpdate(applicationId)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.APPLICATION_NOT_FOUND));
            String currentStatus = locked.status();
            if (ApplicationStatuses.OFFER_SENT.equals(currentStatus)
                    || ApplicationStatuses.ACCEPTED.equals(currentStatus)) {
                log.warn("当前投递状态不可发放 Offer applicationId={} status={}", applicationId, currentStatus);
                throw new BizException(CommonErrorCode.INVALID_STATE_TRANSITION);
            }
            if (!ApplicationStatuses.INTERVIEW_DONE.equals(currentStatus)
                    && !ApplicationStatuses.OFFER_EXPIRED.equals(currentStatus)
                    && !ApplicationStatuses.DECLINED.equals(currentStatus)) {
                log.warn("D9 拦截：未完成 AI 面试不可发放 Offer applicationId={} status={}", applicationId,
                        currentStatus);
                throw new BizException(ApplicationErrorCode.OFFER_REQUIRES_INTERVIEW);
            }
            long offerId = offerRepository.upsert(locked.id(), locked.companyId(), locked.seekerUserId(), hrUid,
                    locked.jobTitle(), position, salaryDetail, request.onboardDate(), workLocation,
                    request.validUntil(), remark);
            int rows = applicationRepository.updateStatus(applicationId, currentStatus,
                    ApplicationStatuses.OFFER_SENT);
            if (rows == 0) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            timelineRepository.insert(applicationId, currentStatus, ApplicationStatuses.OFFER_SENT,
                    ApplicationStatuses.OPERATOR_HR, hrUid, "HR 发放 Offer");
            return offerRepository.findById(offerId)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.OFFER_NOT_FOUND));
        });
        String jobTitle = app.jobTitle() == null ? "" : app.jobTitle();
        notifyQuietly(saved.seekerUserId(), NOTIFY_OFFER_SENT, "收到 Offer",
                "《" + jobTitle + "》已向您发放 Offer，请在 " + DEADLINE_FORMATTER.format(request.validUntil())
                        + " 前回应");
        return toSeekerView(saved, app);
    }

    /**
     * 本企业 Offer 列表（HR）：先做懒过期；按 created_at DESC。
     */
    public PageResult<OfferHrListItem> listForHr(long hrUid, String authorization, int pageParam, int pageSizeParam) {
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        Long companyId = companyClient.getCompanyId(authorization);
        if (companyId == null) {
            return PageResult.of(0, page, pageSize, List.of());
        }
        lazyExpiryService.expireDueOffersForCompany(companyId);
        long total = offerRepository.countByCompany(companyId);
        List<OfferHrListItem> items = total == 0
                ? List.of()
                : offerRepository.findByCompany(companyId, pageSize, (long) (page - 1) * pageSize).stream()
                .map(row -> new OfferHrListItem(row.id(), row.applicationId(), row.jobId(), row.jobTitle(),
                        row.seekerName(), row.position(), row.status(), row.validUntil(), row.sentAt(),
                        row.respondedAt()))
                .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    // ------------------------------------------------------------------
    // 查询（SEEKER / HR）
    // ------------------------------------------------------------------

    /**
     * 本人 Offer 列表（SEEKER；先做懒过期）。
     */
    public PageResult<OfferSeekerView> listMine(long seekerUid, int pageParam, int pageSizeParam) {
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        lazyExpiryService.expireDueOffersForSeeker(seekerUid);
        long total = offerRepository.countBySeeker(seekerUid);
        List<OfferSeekerView> items = total == 0
                ? List.of()
                : offerRepository.findBySeeker(seekerUid, pageSize, (long) (page - 1) * pageSize).stream()
                .map(row -> new OfferSeekerView(row.id(), row.applicationId(), row.jobTitle(), row.companyName(),
                        row.position(), row.salaryDetail(), row.onboardDate(), row.workLocation(), row.validUntil(),
                        row.remark(), row.status(), row.sentAt(), row.respondedAt()))
                .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * Offer 详情（SEEKER 本人 / HR 本企业）：不存在 40045；越权 20003；懒过期后返回当前状态；
     * HR 视角额外 seekerName。
     */
    public Object detail(long uid, String role, String authorization, long id) {
        Offer offer = offerRepository.findById(id)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.OFFER_NOT_FOUND));
        boolean isSeeker = "SEEKER".equals(role);
        boolean isHr = "HR".equals(role);
        if (!isSeeker && !isHr) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (isSeeker) {
            if (offer.seekerUserId() != uid) {
                throw new BizException(CommonErrorCode.FORBIDDEN);
            }
            Offer fresh = refreshAfterLazyExpire(offer);
            Application app = applicationRepository.findById(fresh.applicationId()).orElse(null);
            return toSeekerView(fresh, app);
        }
        Long companyId = companyClient.getCompanyId(authorization);
        if (companyId == null || offer.companyId() != companyId) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        Offer fresh = refreshAfterLazyExpire(offer);
        Application app = applicationRepository.findById(fresh.applicationId()).orElse(null);
        return toHrView(fresh, app);
    }

    // ------------------------------------------------------------------
    // 候选人回应
    // ------------------------------------------------------------------

    /**
     * 候选人接受 Offer：仅 SENT（否则 40047）；已过期 → 懒过期 + 40048；置 ACCEPTED、responded_at=now；
     * 投递 OFFER_SENT→ACCEPTED + timeline(remark 候选人接受 Offer，入职结案)；通知 HR（OFFER_ACCEPTED）。
     */
    public OfferSeekerView accept(long seekerUid, long id) {
        Offer offer = requireOwnedOffer(seekerUid, id);
        RespondOutcome outcome = transactionTemplate.execute(status -> {
            Offer locked = offerRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.OFFER_NOT_FOUND));
            if (!ApplicationStatuses.OFFER_STATUS_SENT.equals(locked.status())) {
                log.warn("Offer 非 SENT 不可接受 offerId={} status={}", id, locked.status());
                throw new BizException(ApplicationErrorCode.OFFER_STATE_INVALID);
            }
            if (locked.validUntil() != null && OffsetDateTime.now().isAfter(locked.validUntil())) {
                return RespondOutcome.expired(locked);
            }
            int rows = offerRepository.updateResponded(id, ApplicationStatuses.OFFER_STATUS_SENT,
                    ApplicationStatuses.OFFER_STATUS_ACCEPTED);
            if (rows == 0) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            Application app = applicationRepository.findByIdForUpdate(locked.applicationId()).orElse(null);
            if (app != null && ApplicationStatuses.OFFER_SENT.equals(app.status())) {
                if (applicationRepository.updateStatus(app.id(), ApplicationStatuses.OFFER_SENT,
                        ApplicationStatuses.ACCEPTED) > 0) {
                    timelineRepository.insert(app.id(), ApplicationStatuses.OFFER_SENT,
                            ApplicationStatuses.ACCEPTED, ApplicationStatuses.OPERATOR_USER, seekerUid,
                            "候选人接受 Offer，入职结案");
                }
            } else {
                log.warn("Offer 接受时投递状态异常（跳过状态流转） offerId={} applicationId={}", id,
                        locked.applicationId());
            }
            return RespondOutcome.responded(locked);
        });
        if (outcome.expired) {
            lazyExpiryService.expireOfferIfDue(offer);
            throw new BizException(ApplicationErrorCode.OFFER_EXPIRED);
        }
        Offer accepted = offerRepository.findById(id).orElse(offer);
        Application app = applicationRepository.findById(accepted.applicationId()).orElse(null);
        String jobTitle = accepted.jobTitle() == null || accepted.jobTitle().isBlank()
                ? (app == null || app.jobTitle() == null ? "" : app.jobTitle()) : accepted.jobTitle();
        notifyQuietly(accepted.hrUserId(), NOTIFY_OFFER_ACCEPTED, "候选人已接受 Offer",
                "《" + jobTitle + "》候选人已接受 Offer，入职结案");
        return toSeekerView(accepted, app);
    }

    /**
     * 候选人拒绝 Offer：仅 SENT（否则 40047）；已过期 → 懒过期 + 40048；置 DECLINED、responded_at=now；
     * 投递 OFFER_SENT→DECLINED + timeline；通知 HR（OFFER_DECLINED）。
     */
    public OfferSeekerView decline(long seekerUid, long id) {
        Offer offer = requireOwnedOffer(seekerUid, id);
        RespondOutcome outcome = transactionTemplate.execute(status -> {
            Offer locked = offerRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.OFFER_NOT_FOUND));
            if (!ApplicationStatuses.OFFER_STATUS_SENT.equals(locked.status())) {
                log.warn("Offer 非 SENT 不可拒绝 offerId={} status={}", id, locked.status());
                throw new BizException(ApplicationErrorCode.OFFER_STATE_INVALID);
            }
            if (locked.validUntil() != null && OffsetDateTime.now().isAfter(locked.validUntil())) {
                return RespondOutcome.expired(locked);
            }
            int rows = offerRepository.updateResponded(id, ApplicationStatuses.OFFER_STATUS_SENT,
                    ApplicationStatuses.OFFER_STATUS_DECLINED);
            if (rows == 0) {
                throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
            }
            Application app = applicationRepository.findByIdForUpdate(locked.applicationId()).orElse(null);
            if (app != null && ApplicationStatuses.OFFER_SENT.equals(app.status())) {
                if (applicationRepository.updateStatus(app.id(), ApplicationStatuses.OFFER_SENT,
                        ApplicationStatuses.DECLINED) > 0) {
                    timelineRepository.insert(app.id(), ApplicationStatuses.OFFER_SENT,
                            ApplicationStatuses.DECLINED, ApplicationStatuses.OPERATOR_USER, seekerUid,
                            "候选人拒绝 Offer");
                }
            } else {
                log.warn("Offer 拒绝时投递状态异常（跳过状态流转） offerId={} applicationId={}", id,
                        locked.applicationId());
            }
            return RespondOutcome.responded(locked);
        });
        if (outcome.expired) {
            lazyExpiryService.expireOfferIfDue(offer);
            throw new BizException(ApplicationErrorCode.OFFER_EXPIRED);
        }
        Offer declined = offerRepository.findById(id).orElse(offer);
        Application app = applicationRepository.findById(declined.applicationId()).orElse(null);
        String jobTitle = declined.jobTitle() == null || declined.jobTitle().isBlank()
                ? (app == null || app.jobTitle() == null ? "" : app.jobTitle()) : declined.jobTitle();
        notifyQuietly(declined.hrUserId(), NOTIFY_OFFER_DECLINED, "候选人拒绝了 Offer",
                "《" + jobTitle + "》候选人拒绝了 Offer");
        return toSeekerView(declined, app);
    }

    // ------------------------------------------------------------------
    // 内部辅助
    // ------------------------------------------------------------------

    private Offer requireOwnedOffer(long seekerUid, long id) {
        Offer offer = offerRepository.findById(id)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.OFFER_NOT_FOUND));
        if (offer.seekerUserId() != seekerUid) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return offer;
    }

    private Offer refreshAfterLazyExpire(Offer offer) {
        if (lazyExpiryService.expireOfferIfDue(offer)) {
            return offerRepository.findById(offer.id()).orElse(offer);
        }
        return offer;
    }

    private void notifyQuietly(long userId, String type, String title, String content) {
        try {
            eventPublisher.notifyUser(userId, type, title, content);
        } catch (RuntimeException ex) {
            log.error("发送站内信通知失败 type={} userId={}: {}", type, userId, ex.toString());
        }
    }

    private static OfferSeekerView toSeekerView(Offer offer, Application app) {
        return new OfferSeekerView(
                offer.id(), offer.applicationId(), offer.jobTitle(),
                app == null ? null : app.companyName(),
                offer.position(), offer.salaryDetail(), offer.onboardDate(), offer.workLocation(),
                offer.validUntil(), offer.remark(), offer.status(), offer.sentAt(), offer.respondedAt());
    }

    private static OfferHrView toHrView(Offer offer, Application app) {
        return new OfferHrView(
                offer.id(), offer.applicationId(), offer.jobTitle(),
                app == null ? null : app.companyName(),
                offer.seekerUserId(), app == null ? null : app.seekerName(),
                offer.position(), offer.salaryDetail(), offer.onboardDate(), offer.workLocation(),
                offer.validUntil(), offer.remark(), offer.status(), offer.sentAt(), offer.respondedAt());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record RespondOutcome(boolean expired) {
        static RespondOutcome expired(Offer ignored) {
            return new RespondOutcome(true);
        }

        static RespondOutcome responded(Offer ignored) {
            return new RespondOutcome(false);
        }
    }
}
