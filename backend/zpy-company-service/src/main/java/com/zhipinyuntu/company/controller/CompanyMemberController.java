package com.zhipinyuntu.company.controller;

import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.company.dto.AddMemberRequest;
import com.zhipinyuntu.company.dto.CompanyMembersResponse;
import com.zhipinyuntu.company.dto.MemberItem;
import com.zhipinyuntu.company.dto.RemoveMemberResponse;
import com.zhipinyuntu.company.service.CompanyMemberService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 企业成员协作接口（HR-ENT-05，M5_CONTRACTS §1.2 {@code /api/company/members}）。
 *
 * <p>全部要求 role=HR（不符合 20003）；邀请 / 移除仅企业 owner 可调用（成员调用 → 20003，业务层校验）。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/company/members")
public class CompanyMemberController {

    private final CompanyMemberService companyMemberService;

    public CompanyMemberController(CompanyMemberService companyMemberService) {
        this.companyMemberService = companyMemberService;
    }

    /**
     * 企业成员列表（owner 或成员均可）：{@code {companyId, ownerUserId, myRole, members:[...]}}；
     * 不含 owner 本人，手机号脱敏；无公司 → 30003。
     */
    @GetMapping
    public Result<CompanyMembersResponse> listMembers() {
        return Result.ok(companyMemberService.getMembers(Roles.requireHr()));
    }

    /**
     * 邀请成员（owner）：body {@code {phone*}}；用户不存在 / 调用失败 21001、非 HR 靶账号 30012、
     * 已是成员（或 owner 本人）30010；成功返回脱敏成员记录并站内信通知被邀请人。
     */
    @PostMapping
    public Result<MemberItem> addMember(@Valid @RequestBody AddMemberRequest request) {
        return Result.ok(companyMemberService.addMember(Roles.requireHr(), request.phone()));
    }

    /**
     * 移除成员（owner）：不存在 → 30011；成功返回 {@code {removed: true, userId}}。
     */
    @DeleteMapping("/{userId}")
    public Result<RemoveMemberResponse> removeMember(@PathVariable("userId") long userId) {
        return Result.ok(companyMemberService.removeMember(Roles.requireHr(), userId));
    }
}
