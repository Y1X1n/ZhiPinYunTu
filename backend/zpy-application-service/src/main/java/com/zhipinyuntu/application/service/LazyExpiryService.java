package com.zhipinyuntu.application.service;

import com.zhipinyuntu.application.domain.Application;
import com.zhipinyuntu.application.domain.ApplicationStatuses;
import com.zhipinyuntu.application.domain.InterviewInvite;
import com.zhipinyuntu.application.domain.Offer;
import com.zhipinyuntu.application.repository.ApplicationRepository;
import com.zhipinyuntu.application.repository.InterviewInviteRepository;
import com.zhipinyuntu.application.repository.OfferRepository;
import com.zhipinyuntu.application.repository.TimelineRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 懒过期（M2_CONTRACTS §1.2 / §1.4）：在读取 / 操作邀约、Offer 时按截止时间把过期记录置为 EXPIRED，
 * 并按契约联动投递状态与时间线。
 *
 * <ul>
 *   <li>邀约通用规则：{@code PENDING} 且 {@code now > confirm_deadline} → {@code EXPIRED}（不改投递）；
 *       {@code CONFIRMED} 且 {@code now > answer_deadline} → {@code EXPIRED}，投递
 *       {@code INVITED/INTERVIEWING → CHATTING} + timeline(remark {@code 面试邀约已过期})；</li>
 *   <li>邀约确认（confirm）专用规则：{@code PENDING} 过确认截止 → {@code EXPIRED}，投递
 *       {@code INVITED → CHATTING} + timeline(remark {@code 面试邀约已过期})（调用方随后返回 40042）；</li>
 *   <li>Offer：{@code SENT} 且 {@code now > valid_until} → {@code EXPIRED}，投递
 *       {@code OFFER_SENT → OFFER_EXPIRED} + timeline(remark {@code Offer 已过期})。</li>
 * </ul>
 *
 * <p>每个过期动作在独立事务内以 CAS + 行锁执行（调用方抛出 40042/40048 前调用，保证过期结果已提交）。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class LazyExpiryService {

    private static final Logger log = LoggerFactory.getLogger(LazyExpiryService.class);

    /** 邀约过期时间线备注（M2_CONTRACTS §1.2）。 */
    public static final String REMARK_INVITE_EXPIRED = "面试邀约已过期";
    /** Offer 过期时间线备注（M2_CONTRACTS §1.4）。 */
    public static final String REMARK_OFFER_EXPIRED = "Offer 已过期";

    private final InterviewInviteRepository inviteRepository;
    private final OfferRepository offerRepository;
    private final ApplicationRepository applicationRepository;
    private final TimelineRepository timelineRepository;
    private final TransactionTemplate transactionTemplate;

    public LazyExpiryService(InterviewInviteRepository inviteRepository,
                             OfferRepository offerRepository,
                             ApplicationRepository applicationRepository,
                             TimelineRepository timelineRepository,
                             PlatformTransactionManager transactionManager) {
        this.inviteRepository = inviteRepository;
        this.offerRepository = offerRepository;
        this.applicationRepository = applicationRepository;
        this.timelineRepository = timelineRepository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------
    // 邀约
    // ------------------------------------------------------------------

    /**
     * 邀约通用懒过期：PENDING 过确认截止 → EXPIRED；CONFIRMED 过作答截止 → EXPIRED + 投递 INVITED/INTERVIEWING→CHATTING + timeline。
     *
     * @param invite 当前读到的邀约（调用前的最新状态）
     * @return 是否发生了过期
     */
    public boolean expireInviteIfDue(InterviewInvite invite) {
        if (invite == null) {
            return false;
        }
        OffsetDateTime now = OffsetDateTime.now();
        boolean pendingDue = ApplicationStatuses.INVITE_PENDING.equals(invite.status())
                && invite.confirmDeadline() != null && now.isAfter(invite.confirmDeadline());
        boolean confirmedDue = ApplicationStatuses.INVITE_CONFIRMED.equals(invite.status())
                && invite.answerDeadline() != null && now.isAfter(invite.answerDeadline());
        if (!pendingDue && !confirmedDue) {
            return false;
        }
        Boolean expired = transactionTemplate.execute(status -> {
            InterviewInvite locked = inviteRepository.findByIdForUpdate(invite.id()).orElse(null);
            if (locked == null) {
                return false;
            }
            OffsetDateTime current = OffsetDateTime.now();
            if (ApplicationStatuses.INVITE_PENDING.equals(locked.status())
                    && locked.confirmDeadline() != null && current.isAfter(locked.confirmDeadline())) {
                int rows = inviteRepository.updateStatus(locked.id(), ApplicationStatuses.INVITE_PENDING,
                        ApplicationStatuses.INVITE_EXPIRED);
                log.info("邀约懒过期（PENDING→EXPIRED） inviteId={} rows={}", locked.id(), rows);
                return rows > 0;
            }
            if (ApplicationStatuses.INVITE_CONFIRMED.equals(locked.status())
                    && locked.answerDeadline() != null && current.isAfter(locked.answerDeadline())) {
                if (inviteRepository.updateStatus(locked.id(), ApplicationStatuses.INVITE_CONFIRMED,
                        ApplicationStatuses.INVITE_EXPIRED) == 0) {
                    return false;
                }
                moveApplicationBackToChatting(locked.applicationId());
                log.info("邀约懒过期（CONFIRMED→EXPIRED） inviteId={} applicationId={}", locked.id(),
                        locked.applicationId());
                return true;
            }
            return false;
        });
        return Boolean.TRUE.equals(expired);
    }

    /**
     * 邀约确认（confirm）专用懒过期：仅处理 PENDING 过确认截止 → EXPIRED，投递 INVITED→CHATTING + timeline。
     *
     * @return 是否因过期而置为 EXPIRED（调用方应返回 40042）
     */
    public boolean expireInviteForConfirm(InterviewInvite invite) {
        if (invite == null || !ApplicationStatuses.INVITE_PENDING.equals(invite.status())
                || invite.confirmDeadline() == null || !OffsetDateTime.now().isAfter(invite.confirmDeadline())) {
            return false;
        }
        Boolean expired = transactionTemplate.execute(status -> {
            InterviewInvite locked = inviteRepository.findByIdForUpdate(invite.id()).orElse(null);
            if (locked == null || !ApplicationStatuses.INVITE_PENDING.equals(locked.status())
                    || locked.confirmDeadline() == null
                    || !OffsetDateTime.now().isAfter(locked.confirmDeadline())) {
                return false;
            }
            if (inviteRepository.updateStatus(locked.id(), ApplicationStatuses.INVITE_PENDING,
                    ApplicationStatuses.INVITE_EXPIRED) == 0) {
                return false;
            }
            Application app = applicationRepository.findByIdForUpdate(locked.applicationId()).orElse(null);
            if (app != null && ApplicationStatuses.INVITED.equals(app.status())) {
                if (applicationRepository.updateStatus(app.id(), ApplicationStatuses.INVITED,
                        ApplicationStatuses.CHATTING) > 0) {
                    timelineRepository.insert(app.id(), ApplicationStatuses.INVITED, ApplicationStatuses.CHATTING,
                            ApplicationStatuses.OPERATOR_SYSTEM, null, REMARK_INVITE_EXPIRED);
                }
            }
            log.info("邀约确认时已过期（PENDING→EXPIRED） inviteId={} applicationId={}", locked.id(),
                    locked.applicationId());
            return true;
        });
        return Boolean.TRUE.equals(expired);
    }

    /**
     * 本企业到期邀约批量懒过期（HR 邀约列表）。
     */
    public void expireDueInvitesForCompany(long companyId) {
        List<InterviewInvite> due = inviteRepository.findDueByCompany(companyId, OffsetDateTime.now());
        for (InterviewInvite invite : due) {
            expireInviteIfDue(invite);
        }
    }

    /**
     * 本人到期邀约批量懒过期（SEEKER 邀约列表）。
     */
    public void expireDueInvitesForSeeker(long seekerUserId) {
        List<InterviewInvite> due = inviteRepository.findDueBySeeker(seekerUserId, OffsetDateTime.now());
        for (InterviewInvite invite : due) {
            expireInviteIfDue(invite);
        }
    }

    private void moveApplicationBackToChatting(long applicationId) {
        Application app = applicationRepository.findByIdForUpdate(applicationId).orElse(null);
        if (app == null) {
            return;
        }
        if (ApplicationStatuses.INVITED.equals(app.status()) || ApplicationStatuses.INTERVIEWING.equals(app.status())) {
            if (applicationRepository.updateStatus(app.id(), app.status(), ApplicationStatuses.CHATTING) > 0) {
                timelineRepository.insert(app.id(), app.status(), ApplicationStatuses.CHATTING,
                        ApplicationStatuses.OPERATOR_SYSTEM, null, REMARK_INVITE_EXPIRED);
            }
        }
    }

    // ------------------------------------------------------------------
    // Offer
    // ------------------------------------------------------------------

    /**
     * Offer 懒过期：SENT 且 now > valid_until → EXPIRED，投递 OFFER_SENT→OFFER_EXPIRED + timeline。
     *
     * @return 是否发生了过期
     */
    public boolean expireOfferIfDue(Offer offer) {
        if (offer == null) {
            return false;
        }
        OffsetDateTime now = OffsetDateTime.now();
        if (!ApplicationStatuses.OFFER_STATUS_SENT.equals(offer.status())
                || offer.validUntil() == null || !now.isAfter(offer.validUntil())) {
            return false;
        }
        Boolean expired = transactionTemplate.execute(status -> {
            Offer locked = offerRepository.findByIdForUpdate(offer.id()).orElse(null);
            if (locked == null || !ApplicationStatuses.OFFER_STATUS_SENT.equals(locked.status())
                    || locked.validUntil() == null || !OffsetDateTime.now().isAfter(locked.validUntil())) {
                return false;
            }
            if (offerRepository.updateStatus(locked.id(), ApplicationStatuses.OFFER_STATUS_SENT,
                    ApplicationStatuses.OFFER_STATUS_EXPIRED) == 0) {
                return false;
            }
            Application app = applicationRepository.findByIdForUpdate(locked.applicationId()).orElse(null);
            if (app != null && ApplicationStatuses.OFFER_SENT.equals(app.status())) {
                if (applicationRepository.updateStatus(app.id(), ApplicationStatuses.OFFER_SENT,
                        ApplicationStatuses.OFFER_EXPIRED) > 0) {
                    timelineRepository.insert(app.id(), ApplicationStatuses.OFFER_SENT,
                            ApplicationStatuses.OFFER_EXPIRED, ApplicationStatuses.OPERATOR_SYSTEM, null,
                            REMARK_OFFER_EXPIRED);
                }
            }
            log.info("Offer 懒过期（SENT→EXPIRED） offerId={} applicationId={}", locked.id(), locked.applicationId());
            return true;
        });
        return Boolean.TRUE.equals(expired);
    }

    /**
     * 本人到期 Offer 批量懒过期（SEEKER Offer 列表）。
     */
    public void expireDueOffersForSeeker(long seekerUserId) {
        List<Offer> due = offerRepository.findDueBySeeker(seekerUserId, OffsetDateTime.now());
        for (Offer offer : due) {
            expireOfferIfDue(offer);
        }
    }

    /**
     * 本企业到期 Offer 批量懒过期（HR Offer 列表）。
     */
    public void expireDueOffersForCompany(long companyId) {
        List<Offer> due = offerRepository.findDueByCompany(companyId, OffsetDateTime.now());
        for (Offer offer : due) {
            expireOfferIfDue(offer);
        }
    }
}
