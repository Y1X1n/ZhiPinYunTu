package com.zhipinyuntu.notify.controller;

import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.notify.dto.NotificationResponse;
import com.zhipinyuntu.notify.dto.ReadAllResponse;
import com.zhipinyuntu.notify.dto.ReadResponse;
import com.zhipinyuntu.notify.dto.UnreadCountResponse;
import com.zhipinyuntu.notify.service.NotificationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 站内信接口（NTF-01，M1_CONTRACTS §3 `/api/notify/notifications`），全部需登录态。
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/notify/notifications")
public class NotificationController {

    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    /**
     * 当前用户站内信分页：{@code ?page=1&pageSize=20&unreadOnly=false}，按 created_at desc；
     * 返回 {@code PageResult<{id,type,title,content,channel,isRead,createdAt}>}。
     */
    @GetMapping
    public Result<PageResult<NotificationResponse>> list(
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "20") int pageSize,
            @RequestParam(value = "unreadOnly", required = false, defaultValue = "false") boolean unreadOnly) {
        return Result.ok(notificationService.list(UserContext.requireUid(), page, pageSize, unreadOnly));
    }

    /**
     * 当前用户未读数：{@code {"count": n}}。
     */
    @GetMapping("/unread-count")
    public Result<UnreadCountResponse> unreadCount() {
        return Result.ok(new UnreadCountResponse(notificationService.unreadCount(UserContext.requireUid())));
    }

    /**
     * 单条标已读（仅本人；非本人 / 不存在 20003）：返回 {@code {id,isRead:true}}。
     */
    @PostMapping("/{id}/read")
    public Result<ReadResponse> markRead(@PathVariable("id") long id) {
        return Result.ok(notificationService.markRead(UserContext.requireUid(), id));
    }

    /**
     * 全部标已读：返回 {@code {"updated": n}}。
     */
    @PostMapping("/read-all")
    public Result<ReadAllResponse> readAll() {
        return Result.ok(new ReadAllResponse(notificationService.markAllRead(UserContext.requireUid())));
    }
}
