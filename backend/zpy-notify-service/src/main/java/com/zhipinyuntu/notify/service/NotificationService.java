package com.zhipinyuntu.notify.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.notify.domain.Notification;
import com.zhipinyuntu.notify.dto.NotificationResponse;
import com.zhipinyuntu.notify.dto.ReadResponse;
import com.zhipinyuntu.notify.repository.NotificationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 站内信业务（NTF-01 / NTF-02，M1_CONTRACTS §3）。
 *
 * @author zhipinyuntu
 */
@Service
public class NotificationService {

    /** 站内信渠道。 */
    public static final String CHANNEL_IN_APP = "IN_APP";
    /** 列表默认 pageSize。 */
    public static final int DEFAULT_PAGE_SIZE = 20;

    private final NotificationRepository notificationRepository;

    public NotificationService(NotificationRepository notificationRepository) {
        this.notificationRepository = notificationRepository;
    }

    /**
     * 当前用户站内信分页（按 created_at desc）。
     */
    @Transactional(readOnly = true)
    public PageResult<NotificationResponse> list(long userId, int pageParam, int pageSizeParam, boolean unreadOnly) {
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, DEFAULT_PAGE_SIZE);
        long total = notificationRepository.countByUser(userId, unreadOnly);
        List<NotificationResponse> items = total == 0
                ? List.of()
                : notificationRepository
                .listByUser(userId, unreadOnly, pageSize, (long) (page - 1) * pageSize)
                .stream()
                .map(NotificationResponse::from)
                .toList();
        return PageResult.of(total, page, pageSize, items);
    }

    /**
     * 当前用户未读数。
     */
    @Transactional(readOnly = true)
    public long unreadCount(long userId) {
        return notificationRepository.countUnread(userId);
    }

    /**
     * 标记单条已读（仅本人）：不存在或非本人一律 20003。
     */
    @Transactional
    public ReadResponse markRead(long userId, long notificationId) {
        Notification notification = notificationRepository.findById(notificationId)
                .orElseThrow(() -> new BizException(CommonErrorCode.FORBIDDEN));
        if (notification.userId() != userId) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (!notification.isRead()) {
            notificationRepository.markRead(notificationId, userId);
        }
        return new ReadResponse(notificationId, true);
    }

    /**
     * 当前用户全部标已读，返回本次更新条数。
     */
    @Transactional
    public long markAllRead(long userId) {
        return notificationRepository.markAllRead(userId);
    }

    /**
     * Kafka 事件落库（幂等）：eventId 重复时忽略并返回 false。
     */
    @Transactional
    public boolean createFromEvent(String eventId, long userId, String type, String title, String content) {
        return notificationRepository.insertIfAbsent(eventId, userId, type, title, content, CHANNEL_IN_APP);
    }
}
