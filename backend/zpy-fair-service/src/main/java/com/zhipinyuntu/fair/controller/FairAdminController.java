package com.zhipinyuntu.fair.controller;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.fair.dto.AdminParticipationItem;
import com.zhipinyuntu.fair.dto.CreateFairRequest;
import com.zhipinyuntu.fair.dto.FairAdminResponse;
import com.zhipinyuntu.fair.dto.RejectParticipationRequest;
import com.zhipinyuntu.fair.dto.UpdateFairRequest;
import com.zhipinyuntu.fair.service.FairAdminService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端招聘会管理与参展报名审核接口（M3_CONTRACTS §1 `/api/fair/admin`）。
 *
 * <p>全部要求 role=ADMIN 且具备权限点 {@code fair:manage}（不符合或缺少权限点 20003）。列表 {@code status} 为空 / 缺省时返回全部记录
 * （前端「全部」即不传），传具体值则精确过滤。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/fair/admin")
public class FairAdminController {

    private final FairAdminService fairAdminService;

    public FairAdminController(FairAdminService fairAdminService) {
        this.fairAdminService = fairAdminService;
    }

    /**
     * 招聘会列表（全部状态）：{@code ?status=&page=&pageSize=}；含 companyCount / pendingCount。
     */
    @GetMapping("/fairs")
    public Result<PageResult<FairAdminResponse>> listFairs(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        Roles.requireAdmin("fair:manage");
        return Result.ok(fairAdminService.listFairs(status, page, pageSize));
    }

    /**
     * 新建招聘会：body {@code {title*, type*, startAt*, endAt*, location?, onlineUrl?, description?, coverUrl?}}；
     * 校验 endAt &gt; startAt（否则 10002）；建 DRAFT；返回招聘会。
     */
    @PostMapping("/fairs")
    public Result<FairAdminResponse> createFair(@Valid @RequestBody CreateFairRequest request) {
        long adminUid = Roles.requireAdmin("fair:manage");
        return Result.ok(fairAdminService.createFair(adminUid, request));
    }

    /**
     * 编辑招聘会：仅 DRAFT / PUBLISHED 可改（OFFLINE → 42002；不存在 42001）；返回招聘会。
     */
    @PutMapping("/fairs/{id}")
    public Result<FairAdminResponse> updateFair(@PathVariable("id") long id,
                                                @Valid @RequestBody UpdateFairRequest request) {
        Roles.requireAdmin("fair:manage");
        return Result.ok(fairAdminService.updateFair(id, request));
    }

    /**
     * 发布招聘会：仅 DRAFT → PUBLISHED（否则 42002）；返回招聘会。
     */
    @PostMapping("/fairs/{id}/publish")
    public Result<FairAdminResponse> publish(@PathVariable("id") long id) {
        Roles.requireAdmin("fair:manage");
        return Result.ok(fairAdminService.publish(id));
    }

    /**
     * 下线招聘会：仅 PUBLISHED → OFFLINE（否则 42002）；返回招聘会。
     */
    @PostMapping("/fairs/{id}/offline")
    public Result<FairAdminResponse> offline(@PathVariable("id") long id) {
        Roles.requireAdmin("fair:manage");
        return Result.ok(fairAdminService.offline(id));
    }

    /**
     * 参展报名审核队列：{@code ?status=&page=&pageSize=}；status 为空返回全部，否则按状态精确过滤；
     * 返回 PageResult&lt;{id, fairId, fairTitle, companyId, companyName, status, rejectReason, createdAt}&gt;。
     */
    @GetMapping("/participations")
    public Result<PageResult<AdminParticipationItem>> listParticipations(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        Roles.requireAdmin("fair:manage");
        return Result.ok(fairAdminService.listParticipations(status, page, pageSize));
    }

    /**
     * 通过参展报名：仅 PENDING → APPROVED（否则 42005）；通知报名 HR（FAIR_AUDIT）；返回报名记录。
     */
    @PostMapping("/participations/{id}/approve")
    public Result<AdminParticipationItem> approveParticipation(@PathVariable("id") long id) {
        long adminUid = Roles.requireAdmin("fair:manage");
        return Result.ok(fairAdminService.approveParticipation(id, adminUid));
    }

    /**
     * 驳回参展报名：body {@code {reason*}}；仅 PENDING → REJECTED（否则 42005）；通知报名 HR（FAIR_AUDIT）；返回报名记录。
     */
    @PostMapping("/participations/{id}/reject")
    public Result<AdminParticipationItem> rejectParticipation(@PathVariable("id") long id,
                                                              @Valid @RequestBody RejectParticipationRequest request) {
        long adminUid = Roles.requireAdmin("fair:manage");
        return Result.ok(fairAdminService.rejectParticipation(id, adminUid, request.reason()));
    }
}
