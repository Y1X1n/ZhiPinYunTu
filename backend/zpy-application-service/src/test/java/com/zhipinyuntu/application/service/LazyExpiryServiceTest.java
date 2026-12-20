package com.zhipinyuntu.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.application.domain.Application;
import com.zhipinyuntu.application.domain.InterviewInvite;
import com.zhipinyuntu.application.domain.Offer;
import com.zhipinyuntu.application.repository.ApplicationRepository;
import com.zhipinyuntu.application.repository.InterviewInviteRepository;
import com.zhipinyuntu.application.repository.OfferRepository;
import com.zhipinyuntu.application.repository.TimelineRepository;
import com.zhipinyuntu.application.support.DirectTransactionManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * LazyExpiryService 单测：邀约 / Offer 懒过期的状态迁移与时间线（PENDING→EXPIRED 不改投递；
 * CONFIRMED→EXPIRED 投递 INVITED/INTERVIEWING→CHATTING；SENT→EXPIRED 投递 OFFER_SENT→OFFER_EXPIRED）。
 */
@ExtendWith(MockitoExtension.class)
class LazyExpiryServiceTest {

    private static final long APP_ID = 1001L;
    private static final long INVITE_ID = 500L;
    private static final long OFFER_ID = 600L;
    private static final long COMPANY_ID = 5L;
    private static final long SEEKER_UID = 11L;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Mock
    private InterviewInviteRepository inviteRepository;
    @Mock
    private OfferRepository offerRepository;
    @Mock
    private ApplicationRepository applicationRepository;
    @Mock
    private TimelineRepository timelineRepository;

    private LazyExpiryService service;

    @BeforeEach
    void setUp() {
        service = new LazyExpiryService(inviteRepository, offerRepository, applicationRepository,
                timelineRepository, DirectTransactionManager.create());
    }

    private Application application(String status) {
        OffsetDateTime now = OffsetDateTime.now();
        return new Application(APP_ID, 100L, COMPANY_ID, SEEKER_UID, "r-1", null, "Java后端", "某某科技",
                status, "APPLY", null, null, null, "DONE", 0, now, now);
    }

    private InterviewInvite invite(String status, OffsetDateTime confirmDeadline, OffsetDateTime answerDeadline) {
        OffsetDateTime now = OffsetDateTime.now();
        return new InterviewInvite(INVITE_ID, APP_ID, 100L, COMPANY_ID, SEEKER_UID, 7L, status, null, null,
                confirmDeadline, answerDeadline, null, false, false, now, now);
    }

    private Offer offer(String status, OffsetDateTime validUntil) {
        OffsetDateTime now = OffsetDateTime.now();
        return new Offer(OFFER_ID, APP_ID, COMPANY_ID, SEEKER_UID, 7L, "Java后端", "Java后端工程师", "25K",
                LocalDate.now().plusDays(10), "上海", validUntil, null, status, now, null, now, now);
    }

    // ------------------------------------------------------------------
    // 邀约
    // ------------------------------------------------------------------

    @Test
    void expireInviteIfDue_pendingPastConfirmDeadline_marksExpiredWithoutTouchingApplication() {
        InterviewInvite pending = invite("PENDING", OffsetDateTime.now().minusMinutes(1),
                OffsetDateTime.now().plusDays(3));
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(pending));
        when(inviteRepository.updateStatus(INVITE_ID, "PENDING", "EXPIRED")).thenReturn(1);

        boolean expired = service.expireInviteIfDue(pending);

        assertThat(expired).isTrue();
        verify(inviteRepository).updateStatus(INVITE_ID, "PENDING", "EXPIRED");
        verifyNoInteractions(applicationRepository, timelineRepository, offerRepository);
    }

    @Test
    void expireInviteIfDue_confirmedPastAnswerDeadline_invitedAppMovesToChattingWithTimeline() {
        InterviewInvite confirmed = invite("CONFIRMED", OffsetDateTime.now().minusDays(2),
                OffsetDateTime.now().minusMinutes(1));
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(confirmed));
        when(inviteRepository.updateStatus(INVITE_ID, "CONFIRMED", "EXPIRED")).thenReturn(1);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("INVITED")));
        when(applicationRepository.updateStatus(APP_ID, "INVITED", "CHATTING")).thenReturn(1);

        boolean expired = service.expireInviteIfDue(confirmed);

        assertThat(expired).isTrue();
        verify(inviteRepository).updateStatus(INVITE_ID, "CONFIRMED", "EXPIRED");
        verify(applicationRepository).updateStatus(APP_ID, "INVITED", "CHATTING");
        verify(timelineRepository).insert(APP_ID, "INVITED", "CHATTING", "SYSTEM", null, "面试邀约已过期");
    }

    @Test
    void expireInviteIfDue_confirmedPastDeadline_interviewingAppMovesToChatting() {
        InterviewInvite confirmed = invite("CONFIRMED", OffsetDateTime.now().minusDays(2),
                OffsetDateTime.now().minusMinutes(1));
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(confirmed));
        when(inviteRepository.updateStatus(INVITE_ID, "CONFIRMED", "EXPIRED")).thenReturn(1);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("INTERVIEWING")));
        when(applicationRepository.updateStatus(APP_ID, "INTERVIEWING", "CHATTING")).thenReturn(1);

        boolean expired = service.expireInviteIfDue(confirmed);

        assertThat(expired).isTrue();
        verify(timelineRepository).insert(APP_ID, "INTERVIEWING", "CHATTING", "SYSTEM", null, "面试邀约已过期");
    }

    @Test
    void expireInviteIfDue_notDue_returnsFalseWithoutDbAccess() {
        InterviewInvite pending = invite("PENDING", OffsetDateTime.now().plusHours(1),
                OffsetDateTime.now().plusDays(3));
        InterviewInvite confirmed = invite("CONFIRMED", OffsetDateTime.now().minusDays(2),
                OffsetDateTime.now().plusHours(1));
        InterviewInvite completed = invite("COMPLETED", OffsetDateTime.now().minusDays(2),
                OffsetDateTime.now().minusDays(1));

        assertThat(service.expireInviteIfDue(pending)).isFalse();
        assertThat(service.expireInviteIfDue(confirmed)).isFalse();
        assertThat(service.expireInviteIfDue(completed)).isFalse();
        assertThat(service.expireInviteIfDue(null)).isFalse();
        verifyNoInteractions(inviteRepository, applicationRepository, timelineRepository);
    }

    @Test
    void expireInviteForConfirm_pendingPastDeadline_movesInvitedAppToChatting() {
        InterviewInvite pending = invite("PENDING", OffsetDateTime.now().minusMinutes(1),
                OffsetDateTime.now().plusDays(3));
        when(inviteRepository.findByIdForUpdate(INVITE_ID)).thenReturn(Optional.of(pending));
        when(inviteRepository.updateStatus(INVITE_ID, "PENDING", "EXPIRED")).thenReturn(1);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("INVITED")));
        when(applicationRepository.updateStatus(APP_ID, "INVITED", "CHATTING")).thenReturn(1);

        boolean expired = service.expireInviteForConfirm(pending);

        assertThat(expired).isTrue();
        verify(timelineRepository).insert(APP_ID, "INVITED", "CHATTING", "SYSTEM", null, "面试邀约已过期");
    }

    @Test
    void expireInviteForConfirm_notExpired_returnsFalse() {
        InterviewInvite pending = invite("PENDING", OffsetDateTime.now().plusHours(1),
                OffsetDateTime.now().plusDays(3));
        assertThat(service.expireInviteForConfirm(pending)).isFalse();
        verifyNoInteractions(inviteRepository, applicationRepository, timelineRepository);
    }

    // ------------------------------------------------------------------
    // Offer
    // ------------------------------------------------------------------

    @Test
    void expireOfferIfDue_sentPastValidUntil_expiresOfferAndApplicationWithTimeline() {
        Offer sent = offer("SENT", OffsetDateTime.now().minusMinutes(1));
        when(offerRepository.findByIdForUpdate(OFFER_ID)).thenReturn(Optional.of(sent));
        when(offerRepository.updateStatus(OFFER_ID, "SENT", "EXPIRED")).thenReturn(1);
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("OFFER_SENT")));
        when(applicationRepository.updateStatus(APP_ID, "OFFER_SENT", "OFFER_EXPIRED")).thenReturn(1);

        boolean expired = service.expireOfferIfDue(sent);

        assertThat(expired).isTrue();
        verify(offerRepository).updateStatus(OFFER_ID, "SENT", "EXPIRED");
        verify(applicationRepository).updateStatus(APP_ID, "OFFER_SENT", "OFFER_EXPIRED");
        verify(timelineRepository).insert(APP_ID, "OFFER_SENT", "OFFER_EXPIRED", "SYSTEM", null, "Offer 已过期");
    }

    @Test
    void expireOfferIfDue_notDueOrNotSent_returnsFalse() {
        Offer future = offer("SENT", OffsetDateTime.now().plusDays(1));
        Offer accepted = offer("ACCEPTED", OffsetDateTime.now().minusDays(1));

        assertThat(service.expireOfferIfDue(future)).isFalse();
        assertThat(service.expireOfferIfDue(accepted)).isFalse();
        assertThat(service.expireOfferIfDue(null)).isFalse();
        verifyNoInteractions(offerRepository, applicationRepository, timelineRepository);
    }

    @Test
    void expireOfferIfDue_casConflict_returnsFalseWithoutApplicationChange() {
        Offer sent = offer("SENT", OffsetDateTime.now().minusMinutes(1));
        when(offerRepository.findByIdForUpdate(OFFER_ID)).thenReturn(Optional.of(sent));
        when(offerRepository.updateStatus(OFFER_ID, "SENT", "EXPIRED")).thenReturn(0);

        assertThat(service.expireOfferIfDue(sent)).isFalse();
        verify(applicationRepository, never()).updateStatus(anyLong(), anyString(), anyString());
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
    }
}
