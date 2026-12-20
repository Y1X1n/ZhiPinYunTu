package com.zhipinyuntu.application.service;

import com.zhipinyuntu.application.client.CompanyClient;
import com.zhipinyuntu.application.domain.Application;
import com.zhipinyuntu.application.domain.ApplicationStatuses;
import com.zhipinyuntu.application.domain.Conversation;
import com.zhipinyuntu.application.domain.Message;
import com.zhipinyuntu.application.dto.ConversationMineItem;
import com.zhipinyuntu.application.dto.ConversationView;
import com.zhipinyuntu.application.dto.MessageListResponse;
import com.zhipinyuntu.application.dto.MessageSendRequest;
import com.zhipinyuntu.application.dto.MessageView;
import com.zhipinyuntu.application.dto.ReadResponse;
import com.zhipinyuntu.application.error.ApplicationErrorCode;
import com.zhipinyuntu.application.repository.ApplicationRepository;
import com.zhipinyuntu.application.repository.ConversationRepository;
import com.zhipinyuntu.application.repository.ConversationRepository.ConversationListRow;
import com.zhipinyuntu.application.repository.MessageRepository;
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
 * 沟通（站内会话 / 消息）业务（M2_CONTRACTS §1.1）。
 *
 * <ul>
 *   <li>HR 获取或创建投递会话（幂等；新建且投递 TO_REVIEW → CHATTING + timeline；终态 40003）；</li>
 *   <li>我的会话列表（HR / SEEKER 各自视角；peerName、最后一条消息预览、对方未读数）；</li>
 *   <li>消息列表（参与者本人；省略 afterId 取最近 limit 条，提供 afterId 取增量；升序）；</li>
 *   <li>发送消息（1–2000 字；更新会话 last_message_at；Kafka 通知对方 CHAT_MESSAGE）；</li>
 *   <li>标记已读（把对方发来的消息置 is_read=true）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class ConversationService {

    private static final Logger log = LoggerFactory.getLogger(ConversationService.class);

    /** 站内信类型：收到新沟通消息。 */
    public static final String NOTIFY_TYPE_CHAT_MESSAGE = "CHAT_MESSAGE";
    /** 消息最大长度。 */
    public static final int MAX_CONTENT_LENGTH = 2000;
    /** 通知预览最大长度。 */
    public static final int PREVIEW_LENGTH = 100;
    /** 默认每页会话数。 */
    private static final int DEFAULT_PAGE_SIZE = 20;
    /** 默认消息条数。 */
    private static final int DEFAULT_MESSAGE_LIMIT = 50;
    /** 单次消息条数上限。 */
    private static final int MAX_MESSAGE_LIMIT = 200;

    /** 不可再发起沟通的终态（M2_CONTRACTS §1.1）。 */
    private static final Set<String> TERMINAL_STATUSES = Set.of(
            ApplicationStatuses.REJECTED, ApplicationStatuses.ACCEPTED, ApplicationStatuses.DECLINED,
            ApplicationStatuses.OFFER_EXPIRED);

    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final ApplicationRepository applicationRepository;
    private final TimelineRepository timelineRepository;
    private final CompanyClient companyClient;
    private final EventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;

    public ConversationService(ConversationRepository conversationRepository,
                               MessageRepository messageRepository,
                               ApplicationRepository applicationRepository,
                               TimelineRepository timelineRepository,
                               CompanyClient companyClient,
                               EventPublisher eventPublisher,
                               PlatformTransactionManager transactionManager) {
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.applicationRepository = applicationRepository;
        this.timelineRepository = timelineRepository;
        this.companyClient = companyClient;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 获取或创建投递会话（HR 本企业；幂等）：新建且投递为 TO_REVIEW → 置 CHATTING + timeline(remark HR 发起沟通)；
     * 终态（REJECTED/ACCEPTED/DECLINED/OFFER_EXPIRED）→ 40003。
     */
    public ConversationView openConversation(long hrUid, String authorization, long applicationId) {
        Application app = applicationRepository.findById(applicationId)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.APPLICATION_NOT_FOUND));
        Long companyId = companyClient.getCompanyId(authorization);
        if (companyId == null || app.companyId() != companyId) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        Optional<Conversation> existing = conversationRepository.findByApplicationId(applicationId);
        if (existing.isPresent()) {
            return toView(existing.get());
        }
        Conversation created = transactionTemplate.execute(status -> {
            Application locked = applicationRepository.findByIdForUpdate(applicationId)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.APPLICATION_NOT_FOUND));
            if (TERMINAL_STATUSES.contains(locked.status())) {
                log.warn("终态投递不可发起沟通 applicationId={} status={}", applicationId, locked.status());
                throw new BizException(CommonErrorCode.INVALID_STATE_TRANSITION);
            }
            Optional<Long> insertedId = conversationRepository.insertIfAbsent(applicationId, hrUid,
                    locked.seekerUserId());
            if (insertedId.isPresent()) {
                if (ApplicationStatuses.TO_REVIEW.equals(locked.status())) {
                    int rows = applicationRepository.updateStatus(applicationId, ApplicationStatuses.TO_REVIEW,
                            ApplicationStatuses.CHATTING);
                    if (rows == 0) {
                        throw new BizException(CommonErrorCode.CONCURRENT_CONFLICT);
                    }
                    timelineRepository.insert(applicationId, ApplicationStatuses.TO_REVIEW,
                            ApplicationStatuses.CHATTING, ApplicationStatuses.OPERATOR_HR, hrUid, "HR 发起沟通");
                }
                return conversationRepository.findById(insertedId.get())
                        .orElseThrow(() -> new BizException(ApplicationErrorCode.CONVERSATION_NOT_FOUND));
            }
            // 并发创建：直接返回已存在的会话
            return conversationRepository.findByApplicationId(applicationId)
                    .orElseThrow(() -> new BizException(ApplicationErrorCode.CONVERSATION_NOT_FOUND));
        });
        return toView(created);
    }

    /**
     * 我的会话列表（HR 看 hr_user_id=uid；SEEKER 看 seeker_user_id=uid；其他角色 20003）。
     */
    public PageResult<ConversationMineItem> listMine(long uid, String role, int pageParam, int pageSizeParam) {
        boolean asHr;
        if ("HR".equals(role)) {
            asHr = true;
        } else if ("SEEKER".equals(role)) {
            asHr = false;
        } else {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, DEFAULT_PAGE_SIZE);
        long total = conversationRepository.countMine(uid, asHr);
        List<ConversationMineItem> items = total == 0
                ? List.of()
                : conversationRepository.findMine(uid, asHr, pageSize, (long) (page - 1) * pageSize).stream()
                .map(row -> toMineItem(row, asHr))
                .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 会话消息列表（参与者本人）：省略 afterId → 最近 limit 条（升序）；提供 → id > afterId 的最多 limit 条（升序）。
     */
    public MessageListResponse listMessages(long uid, long conversationId, Long afterId, Integer limitParam) {
        Conversation conversation = requireParticipant(uid, conversationId);
        int limit = normalizeLimit(limitParam);
        List<Message> messages = afterId == null
                ? messageRepository.findLatest(conversation.id(), limit)
                : messageRepository.findAfter(conversation.id(), afterId, limit);
        List<MessageView> items = messages.stream().map(MessageView::from).toList();
        Long latestId;
        if (!items.isEmpty()) {
            latestId = items.get(items.size() - 1).id();
        } else {
            latestId = afterId;
        }
        return new MessageListResponse(items, latestId);
    }

    /**
     * 发送消息（参与者本人）：content 去首尾空白后 1–2000 字（否则 10002）；入库 + 更新会话 last_message_at +
     * Kafka 通知对方（CHAT_MESSAGE，content 前 100 字）。
     */
    public MessageView sendMessage(long uid, String role, long conversationId, MessageSendRequest request) {
        Conversation conversation = requireParticipant(uid, conversationId);
        String content = request == null || request.content() == null ? "" : request.content().trim();
        if (content.isEmpty() || content.length() > MAX_CONTENT_LENGTH) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "消息内容需为 1-2000 字");
        }
        Message message = transactionTemplate.execute(status -> {
            Message inserted = messageRepository.insert(conversation.id(), uid, role, content);
            conversationRepository.updateLastMessageAt(conversation.id());
            return inserted;
        });
        long peerUserId = conversation.peerOf(uid);
        try {
            eventPublisher.notifyUser(peerUserId, NOTIFY_TYPE_CHAT_MESSAGE, "收到新消息", preview(content));
        } catch (RuntimeException ex) {
            log.error("发送沟通消息站内信失败 conversationId={} peerUserId={}: {}", conversationId, peerUserId,
                    ex.toString());
        }
        return MessageView.from(message);
    }

    /**
     * 标记已读（参与者本人）：把会话中对方发来的未读消息置 is_read=true。
     */
    public ReadResponse markRead(long uid, long conversationId) {
        requireParticipant(uid, conversationId);
        int updated = messageRepository.markRead(conversationId, uid);
        return new ReadResponse(updated);
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private Conversation requireParticipant(long uid, long conversationId) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new BizException(ApplicationErrorCode.CONVERSATION_NOT_FOUND));
        if (!conversation.isParticipant(uid)) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        return conversation;
    }

    private static int normalizeLimit(Integer limitParam) {
        if (limitParam == null || limitParam < 1) {
            return DEFAULT_MESSAGE_LIMIT;
        }
        return Math.min(limitParam, MAX_MESSAGE_LIMIT);
    }

    private static ConversationView toView(Conversation c) {
        return new ConversationView(c.id(), c.applicationId(), c.hrUserId(), c.seekerUserId(), c.lastMessageAt(),
                c.createdAt());
    }

    private static ConversationMineItem toMineItem(ConversationListRow row, boolean asHr) {
        String peerName = asHr ? row.seekerName() : row.companyName();
        return new ConversationMineItem(row.id(), row.applicationId(), row.jobTitle(), row.companyName(), peerName,
                preview(row.lastMessage()), row.lastMessageAt(), row.unreadCount());
    }

    private static String preview(String content) {
        if (content == null) {
            return null;
        }
        return content.length() <= PREVIEW_LENGTH ? content : content.substring(0, PREVIEW_LENGTH);
    }
}
