package com.zhipinyuntu.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.application.client.CompanyClient;
import com.zhipinyuntu.application.domain.Application;
import com.zhipinyuntu.application.domain.Conversation;
import com.zhipinyuntu.application.domain.Message;
import com.zhipinyuntu.application.dto.ConversationMineItem;
import com.zhipinyuntu.application.dto.ConversationView;
import com.zhipinyuntu.application.dto.MessageListResponse;
import com.zhipinyuntu.application.dto.MessageSendRequest;
import com.zhipinyuntu.application.dto.MessageView;
import com.zhipinyuntu.application.dto.ReadResponse;
import com.zhipinyuntu.application.repository.ApplicationRepository;
import com.zhipinyuntu.application.repository.ConversationRepository;
import com.zhipinyuntu.application.repository.ConversationRepository.ConversationListRow;
import com.zhipinyuntu.application.repository.MessageRepository;
import com.zhipinyuntu.application.repository.TimelineRepository;
import com.zhipinyuntu.application.support.DirectTransactionManager;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.common.result.PageResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * ConversationService 单测：发起沟通状态流转（TO_REVIEW→CHATTING + timeline / 终态 40003 / 幂等）、
 * 会话权限（非参与者 20003 / 不存在 40049）、消息校验（1–2000 字 10002）、unreadCount 与通知。
 */
@ExtendWith(MockitoExtension.class)
class ConversationServiceTest {

    private static final long HR_UID = 7L;
    private static final long SEEKER_UID = 11L;
    private static final long OTHER_UID = 99L;
    private static final long COMPANY_ID = 5L;
    private static final long APP_ID = 1001L;
    private static final long CONV_ID = 3001L;
    private static final String HR_AUTH = "Bearer hr-token";

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private MessageRepository messageRepository;
    @Mock
    private ApplicationRepository applicationRepository;
    @Mock
    private TimelineRepository timelineRepository;
    @Mock
    private CompanyClient companyClient;
    @Mock
    private EventPublisher eventPublisher;

    private ConversationService service;

    @BeforeEach
    void setUp() {
        service = new ConversationService(conversationRepository, messageRepository, applicationRepository,
                timelineRepository, companyClient, eventPublisher, DirectTransactionManager.create());
    }

    private Application application(String status) {
        try {
            OffsetDateTime now = OffsetDateTime.now();
            return new Application(APP_ID, 100L, COMPANY_ID, SEEKER_UID, "r-1",
                    objectMapper.readTree("{\"basic\":{\"name\":\"张三\"}}"), "Java后端", "某某科技", status,
                    "APPLY", null, null, null, "DONE", 0, now, now);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Conversation conversation() {
        OffsetDateTime now = OffsetDateTime.now();
        return new Conversation(CONV_ID, APP_ID, HR_UID, SEEKER_UID, null, now, now);
    }

    // ------------------------------------------------------------------
    // POST applications/{id}/conversation
    // ------------------------------------------------------------------

    @Test
    void openConversation_toReview_createsConversationAndMovesToChatting() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW")));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(conversationRepository.findByApplicationId(APP_ID)).thenReturn(Optional.empty());
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW")));
        when(conversationRepository.insertIfAbsent(APP_ID, HR_UID, SEEKER_UID)).thenReturn(Optional.of(CONV_ID));
        when(applicationRepository.updateStatus(APP_ID, "TO_REVIEW", "CHATTING")).thenReturn(1);
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.of(conversation()));

        ConversationView view = service.openConversation(HR_UID, HR_AUTH, APP_ID);

        assertThat(view.id()).isEqualTo(CONV_ID);
        assertThat(view.applicationId()).isEqualTo(APP_ID);
        assertThat(view.hrUserId()).isEqualTo(HR_UID);
        assertThat(view.seekerUserId()).isEqualTo(SEEKER_UID);
        verify(applicationRepository).updateStatus(APP_ID, "TO_REVIEW", "CHATTING");
        verify(timelineRepository).insert(APP_ID, "TO_REVIEW", "CHATTING", "HR", HR_UID, "HR 发起沟通");
    }

    @Test
    void openConversation_existing_isIdempotent() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("CHATTING")));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(conversationRepository.findByApplicationId(APP_ID)).thenReturn(Optional.of(conversation()));

        ConversationView view = service.openConversation(HR_UID, HR_AUTH, APP_ID);

        assertThat(view.id()).isEqualTo(CONV_ID);
        verify(conversationRepository, never()).insertIfAbsent(anyLong(), anyLong(), anyLong());
        verify(applicationRepository, never()).updateStatus(anyLong(), anyString(), anyString());
        verifyNoInteractions(timelineRepository);
    }

    @Test
    void openConversation_terminalApplication_throws40003() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("REJECTED")));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(COMPANY_ID);
        when(conversationRepository.findByApplicationId(APP_ID)).thenReturn(Optional.empty());
        when(applicationRepository.findByIdForUpdate(APP_ID)).thenReturn(Optional.of(application("REJECTED")));

        assertThatThrownBy(() -> service.openConversation(HR_UID, HR_AUTH, APP_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40003));
        verify(conversationRepository, never()).insertIfAbsent(anyLong(), anyLong(), anyLong());
        verify(timelineRepository, never()).insert(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void openConversation_otherCompany_throws20003() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.of(application("TO_REVIEW")));
        when(companyClient.getCompanyId(HR_AUTH)).thenReturn(999L);

        assertThatThrownBy(() -> service.openConversation(HR_UID, HR_AUTH, APP_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(conversationRepository, timelineRepository);
    }

    @Test
    void openConversation_missingApplication_throws40030() {
        when(applicationRepository.findById(APP_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.openConversation(HR_UID, HR_AUTH, APP_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40030));
        verifyNoInteractions(companyClient);
    }

    // ------------------------------------------------------------------
    // conversations/mine
    // ------------------------------------------------------------------

    @Test
    void listMine_hrView_peerNameIsSeekerNameAndUnreadCountKept() {
        OffsetDateTime now = OffsetDateTime.now();
        ConversationListRow row = new ConversationListRow(CONV_ID, APP_ID, "Java后端", "某某科技", "张三",
                "你好，请确认面试时间", now, 2L);
        when(conversationRepository.countMine(HR_UID, true)).thenReturn(1L);
        when(conversationRepository.findMine(HR_UID, true, 20, 0L)).thenReturn(List.of(row));

        PageResult<ConversationMineItem> page = service.listMine(HR_UID, "HR", 1, 20);

        assertThat(page.total()).isEqualTo(1);
        ConversationMineItem item = page.items().get(0);
        assertThat(item.peerName()).isEqualTo("张三");
        assertThat(item.jobTitle()).isEqualTo("Java后端");
        assertThat(item.companyName()).isEqualTo("某某科技");
        assertThat(item.lastMessagePreview()).isEqualTo("你好，请确认面试时间");
        assertThat(item.unreadCount()).isEqualTo(2);
    }

    @Test
    void listMine_seekerView_peerNameIsCompanyName() {
        OffsetDateTime now = OffsetDateTime.now();
        ConversationListRow row = new ConversationListRow(CONV_ID, APP_ID, "Java后端", "某某科技", "张三", "x", now, 1L);
        when(conversationRepository.countMine(SEEKER_UID, false)).thenReturn(1L);
        when(conversationRepository.findMine(SEEKER_UID, false, 10, 0L)).thenReturn(List.of(row));

        PageResult<ConversationMineItem> page = service.listMine(SEEKER_UID, "SEEKER", 1, 10);

        assertThat(page.items().get(0).peerName()).isEqualTo("某某科技");
    }

    @Test
    void listMine_adminRole_throws20003() {
        assertThatThrownBy(() -> service.listMine(1L, "ADMIN", 1, 10))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(conversationRepository);
    }

    @Test
    void listMine_emptySkipsQueryAndClampsPaging() {
        when(conversationRepository.countMine(SEEKER_UID, false)).thenReturn(0L);

        PageResult<ConversationMineItem> page = service.listMine(SEEKER_UID, "SEEKER", 0, 500);

        assertThat(page.page()).isEqualTo(1);
        assertThat(page.pageSize()).isEqualTo(100);
        assertThat(page.items()).isEmpty();
        verify(conversationRepository, never()).findMine(anyLong(), org.mockito.ArgumentMatchers.anyBoolean(),
                anyInt(), anyLong());
    }

    // ------------------------------------------------------------------
    // messages
    // ------------------------------------------------------------------

    @Test
    void listMessages_nonParticipant_throws20003() {
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.of(conversation()));

        assertThatThrownBy(() -> service.listMessages(OTHER_UID, CONV_ID, null, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(messageRepository);
    }

    @Test
    void listMessages_missingConversation_throws40049() {
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.listMessages(HR_UID, CONV_ID, null, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(40049));
    }

    @Test
    void listMessages_withoutAfterId_returnsLatestAscendingAndLatestId() {
        OffsetDateTime now = OffsetDateTime.now();
        Message m1 = new Message(1L, CONV_ID, HR_UID, "HR", "第一条", true, now);
        Message m2 = new Message(2L, CONV_ID, SEEKER_UID, "SEEKER", "第二条", false, now);
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.of(conversation()));
        when(messageRepository.findLatest(CONV_ID, 50)).thenReturn(List.of(m1, m2));

        MessageListResponse resp = service.listMessages(SEEKER_UID, CONV_ID, null, 50);

        assertThat(resp.items()).hasSize(2);
        assertThat(resp.items().get(0).content()).isEqualTo("第一条");
        assertThat(resp.latestId()).isEqualTo(2L);
        verify(messageRepository, never()).findAfter(anyLong(), anyLong(), anyInt());
    }

    @Test
    void listMessages_withAfterId_returnsIncrementalAndLatestId() {
        OffsetDateTime now = OffsetDateTime.now();
        Message m3 = new Message(3L, CONV_ID, HR_UID, "HR", "新消息", false, now);
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.of(conversation()));
        when(messageRepository.findAfter(CONV_ID, 2L, 200)).thenReturn(List.of(m3));

        MessageListResponse resp = service.listMessages(HR_UID, CONV_ID, 2L, 500);

        assertThat(resp.items()).hasSize(1);
        assertThat(resp.latestId()).isEqualTo(3L);
    }

    @Test
    void listMessages_withAfterIdAndNoNew_keepsAfterIdAsLatest() {
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.of(conversation()));
        when(messageRepository.findAfter(CONV_ID, 2L, 50)).thenReturn(List.of());

        MessageListResponse resp = service.listMessages(HR_UID, CONV_ID, 2L, null);

        assertThat(resp.items()).isEmpty();
        assertThat(resp.latestId()).isEqualTo(2L);
    }

    @Test
    void sendMessage_insertsUpdatesConversationAndNotifiesPeer() {
        OffsetDateTime now = OffsetDateTime.now();
        Message inserted = new Message(10L, CONV_ID, HR_UID, "HR", "你好，请确认面试时间", false, now);
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.of(conversation()));
        when(messageRepository.insert(CONV_ID, HR_UID, "HR", "你好，请确认面试时间")).thenReturn(inserted);

        MessageView view = service.sendMessage(HR_UID, "HR", CONV_ID, new MessageSendRequest("  你好，请确认面试时间  "));

        assertThat(view.id()).isEqualTo(10L);
        assertThat(view.senderRole()).isEqualTo("HR");
        assertThat(view.content()).isEqualTo("你好，请确认面试时间");
        verify(conversationRepository).updateLastMessageAt(CONV_ID);
        verify(eventPublisher).notifyUser(SEEKER_UID, "CHAT_MESSAGE", "收到新消息", "你好，请确认面试时间");
    }

    @Test
    void sendMessage_notifyPreviewIsTruncatedTo100Chars() {
        String longContent = "字".repeat(150);
        OffsetDateTime now = OffsetDateTime.now();
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.of(conversation()));
        when(messageRepository.insert(CONV_ID, SEEKER_UID, "SEEKER", longContent))
                .thenReturn(new Message(11L, CONV_ID, SEEKER_UID, "SEEKER", longContent, false, now));

        service.sendMessage(SEEKER_UID, "SEEKER", CONV_ID, new MessageSendRequest(longContent));

        verify(eventPublisher).notifyUser(HR_UID, "CHAT_MESSAGE", "收到新消息", "字".repeat(100));
    }

    @Test
    void sendMessage_blankOrTooLong_throws10002() {
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.of(conversation()));

        assertThatThrownBy(() -> service.sendMessage(HR_UID, "HR", CONV_ID, new MessageSendRequest("   ")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.sendMessage(HR_UID, "HR", CONV_ID, new MessageSendRequest("a".repeat(2001))))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> service.sendMessage(HR_UID, "HR", CONV_ID, null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        verifyNoInteractions(messageRepository, eventPublisher);
    }

    @Test
    void sendMessage_nonParticipant_throws20003() {
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.of(conversation()));

        assertThatThrownBy(() -> service.sendMessage(OTHER_UID, "SEEKER", CONV_ID, new MessageSendRequest("hi")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verifyNoInteractions(messageRepository);
    }

    @Test
    void sendMessage_notifyFailure_stillReturnsMessage() {
        OffsetDateTime now = OffsetDateTime.now();
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.of(conversation()));
        when(messageRepository.insert(CONV_ID, HR_UID, "HR", "hi"))
                .thenReturn(new Message(12L, CONV_ID, HR_UID, "HR", "hi", false, now));
        org.mockito.Mockito.doThrow(new RuntimeException("kafka down"))
                .when(eventPublisher).notifyUser(anyLong(), anyString(), anyString(), anyString());

        MessageView view = service.sendMessage(HR_UID, "HR", CONV_ID, new MessageSendRequest("hi"));

        assertThat(view.id()).isEqualTo(12L);
    }

    @Test
    void markRead_marksPeerMessagesAndReturnsUpdatedCount() {
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.of(conversation()));
        when(messageRepository.markRead(CONV_ID, SEEKER_UID)).thenReturn(2);

        ReadResponse resp = service.markRead(SEEKER_UID, CONV_ID);

        assertThat(resp.updated()).isEqualTo(2);
        verify(messageRepository).markRead(CONV_ID, SEEKER_UID);
    }

    @Test
    void markRead_nonParticipant_throws20003() {
        when(conversationRepository.findById(CONV_ID)).thenReturn(Optional.of(conversation()));

        assertThatThrownBy(() -> service.markRead(OTHER_UID, CONV_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(20003));
        verify(messageRepository, never()).markRead(anyLong(), anyLong());
    }
}
