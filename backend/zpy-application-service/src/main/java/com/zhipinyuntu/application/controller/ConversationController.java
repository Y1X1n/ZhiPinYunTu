package com.zhipinyuntu.application.controller;

import com.zhipinyuntu.application.dto.ConversationMineItem;
import com.zhipinyuntu.application.dto.ConversationView;
import com.zhipinyuntu.application.dto.MessageListResponse;
import com.zhipinyuntu.application.dto.MessageSendRequest;
import com.zhipinyuntu.application.dto.MessageView;
import com.zhipinyuntu.application.dto.ReadResponse;
import com.zhipinyuntu.application.service.ConversationService;
import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 沟通（站内会话 / 消息）接口（M2_CONTRACTS §1.1 {@code /api/application}）。
 *
 * <ul>
 *   <li>POST {@code /applications/{id}/conversation}：HR（本企业）获取或创建投递会话（幂等）；</li>
 *   <li>GET {@code /conversations/mine}：登录（HR 或 SEEKER）我的会话列表；</li>
 *   <li>GET {@code /conversations/{id}/messages}：参与者本人消息列表（afterId / limit）；</li>
 *   <li>POST {@code /conversations/{id}/messages}：参与者本人发送消息（1–2000 字）；</li>
 *   <li>POST {@code /conversations/{id}/read}：参与者本人把对方消息置为已读。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/application")
public class ConversationController {

    private final ConversationService conversationService;

    public ConversationController(ConversationService conversationService) {
        this.conversationService = conversationService;
    }

    /**
     * 获取或创建投递会话（HR 本企业；幂等；新建且投递为 TO_REVIEW → 置 CHATTING + timeline）。
     */
    @PostMapping("/applications/{id}/conversation")
    public Result<ConversationView> openConversation(
            @PathVariable("id") long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long hrUid = Roles.requireHr();
        return Result.ok(conversationService.openConversation(hrUid, authorization, id));
    }

    /**
     * 我的会话列表（HR 或 SEEKER）：按最后消息时间倒序，附对方未读数。
     */
    @GetMapping("/conversations/mine")
    public Result<PageResult<ConversationMineItem>> listMine(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize) {
        AuthUser user = UserContext.require();
        return Result.ok(conversationService.listMine(user.uid(), user.role(), page, pageSize));
    }

    /**
     * 会话消息列表（参与者本人）：省略 afterId 返回最近 limit 条（升序）；提供 afterId 返回 id &gt; afterId 的增量。
     */
    @GetMapping("/conversations/{id}/messages")
    public Result<MessageListResponse> listMessages(
            @PathVariable("id") long id,
            @RequestParam(value = "afterId", required = false) Long afterId,
            @RequestParam(value = "limit", required = false, defaultValue = "50") Integer limit) {
        long uid = UserContext.requireUid();
        return Result.ok(conversationService.listMessages(uid, id, afterId, limit));
    }

    /**
     * 发送消息（参与者本人）：body {@code {content}}（去首尾空白后 1–2000 字）；返回入库后的消息对象。
     */
    @PostMapping("/conversations/{id}/messages")
    public Result<MessageView> sendMessage(
            @PathVariable("id") long id,
            @RequestBody(required = false) MessageSendRequest request) {
        AuthUser user = UserContext.require();
        return Result.ok(conversationService.sendMessage(user.uid(), user.role(), id, request));
    }

    /**
     * 标记已读（参与者本人）：把会话中对方发来的消息置 is_read=true；返回 {@code {updated}}。
     */
    @PostMapping("/conversations/{id}/read")
    public Result<ReadResponse> markRead(@PathVariable("id") long id) {
        long uid = UserContext.requireUid();
        return Result.ok(conversationService.markRead(uid, id));
    }
}
