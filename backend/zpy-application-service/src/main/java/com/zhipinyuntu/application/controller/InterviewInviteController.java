package com.zhipinyuntu.application.controller;

import com.zhipinyuntu.application.dto.InviteCreateRequest;
import com.zhipinyuntu.application.dto.InviteHrListItem;
import com.zhipinyuntu.application.dto.InviteHrView;
import com.zhipinyuntu.application.dto.InviteSeekerListItem;
import com.zhipinyuntu.application.dto.InviteSeekerView;
import com.zhipinyuntu.application.service.InterviewInviteService;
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
 * 面试邀约接口（M2_CONTRACTS §1.2 {@code /api/application}）。
 *
 * <ul>
 *   <li>POST {@code /applications/{id}/interview-invites}：HR（本企业）发起面试邀约；</li>
 *   <li>GET {@code /interview-invites}：HR 本企业邀约列表（status / page / pageSize，先做懒过期）；</li>
 *   <li>GET {@code /interview-invites/mine}：SEEKER 本人邀约列表（不含 report / 评分，D8）；</li>
 *   <li>GET {@code /interview-invites/{id}}：详情（SEEKER 本人 / HR 本企业）；</li>
 *   <li>POST {@code /interview-invites/{id}/confirm}：SEEKER 本人确认参加；</li>
 *   <li>POST {@code /interview-invites/{id}/decline}：SEEKER 本人拒绝；</li>
 *   <li>POST {@code /interview-invites/{id}/withdraw}：HR（本企业）撤回邀约（M6_CONTRACTS §1）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/application")
public class InterviewInviteController {

    private final InterviewInviteService inviteService;

    public InterviewInviteController(InterviewInviteService inviteService) {
        this.inviteService = inviteService;
    }

    /**
     * 发起面试邀约（HR 本企业）：body {@code {note?, focus?, confirmDeadline?, answerDeadline?}}。
     */
    @PostMapping("/applications/{id}/interview-invites")
    public Result<InviteHrView> create(
            @PathVariable("id") long id,
            @RequestBody(required = false) InviteCreateRequest request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long hrUid = Roles.requireHr();
        return Result.ok(inviteService.create(hrUid, authorization, id, request));
    }

    /**
     * 本企业邀约列表（HR）：支持 status 过滤与分页（先做懒过期）。
     */
    @GetMapping("/interview-invites")
    public Result<PageResult<InviteHrListItem>> listForHr(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "10") int pageSize,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long hrUid = Roles.requireHr();
        return Result.ok(inviteService.listForHr(hrUid, authorization, status, page, pageSize));
    }

    /**
     * 本人邀约列表（SEEKER）：按 created_at DESC（不含 report / 评分，D8）。
     */
    @GetMapping("/interview-invites/mine")
    public Result<PageResult<InviteSeekerListItem>> listMine(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "10") int pageSize) {
        long seekerUid = Roles.requireSeeker();
        return Result.ok(inviteService.listMine(seekerUid, page, pageSize));
    }

    /**
     * 邀约详情（SEEKER 本人 / HR 本企业）：不存在 40040；越权 20003。
     */
    @GetMapping("/interview-invites/{id}")
    public Result<Object> detail(
            @PathVariable("id") long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        AuthUser user = UserContext.require();
        return Result.ok(inviteService.detail(user.uid(), user.role(), authorization, id));
    }

    /**
     * 确认参加面试（SEEKER 本人）：仅 PENDING；已过确认截止 → 40042；成功发 Kafka 出题事件并通知 HR。
     */
    @PostMapping("/interview-invites/{id}/confirm")
    public Result<InviteSeekerView> confirm(@PathVariable("id") long id) {
        long seekerUid = Roles.requireSeeker();
        return Result.ok(inviteService.confirm(seekerUid, id));
    }

    /**
     * 拒绝面试邀约（SEEKER 本人）：仅 PENDING；置 DECLINED，投递退回 CHATTING，通知 HR。
     */
    @PostMapping("/interview-invites/{id}/decline")
    public Result<InviteSeekerView> decline(@PathVariable("id") long id) {
        long seekerUid = Roles.requireSeeker();
        return Result.ok(inviteService.decline(seekerUid, id));
    }

    /**
     * 撤回面试邀约（HR 本企业，M6_CONTRACTS §1）：不存在 40040；非本企业 20003；仅 PENDING/CONFIRMED 且投递非
     * INTERVIEWING 可撤回（否则 40041）；置 WITHDRAWN，投递 INVITED→CHATTING，通知候选人。
     */
    @PostMapping("/interview-invites/{id}/withdraw")
    public Result<InviteHrView> withdraw(
            @PathVariable("id") long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        long hrUid = Roles.requireHr();
        return Result.ok(inviteService.withdraw(hrUid, authorization, id));
    }
}
