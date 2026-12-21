package com.zhipinyuntu.company.controller;

import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.company.dto.AuditDetailResponse;
import com.zhipinyuntu.company.dto.AuditListItem;
import com.zhipinyuntu.company.dto.CompanyResponse;
import com.zhipinyuntu.company.dto.RejectRequest;
import com.zhipinyuntu.company.service.CompanyAuditService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端企业认证审核接口（ADM-AUD-01 ~ ADM-AUD-04，M1_CONTRACTS §2 `/api/company/admin/audits`）。
 *
 * <p>全部要求 role=ADMIN 且具备权限点 {@code audit:company}（不符合或缺少权限点 20003）。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/company/admin/audits")
public class CompanyAdminController {

    private final CompanyAuditService companyAuditService;

    public CompanyAdminController(CompanyAuditService companyAuditService) {
        this.companyAuditService = companyAuditService;
    }

    /**
     * 审核队列（ADM-AUD-01）：默认 status=REVIEWING、page=1、pageSize=10；keyword 按 name 模糊。
     */
    @GetMapping
    public Result<PageResult<AuditListItem>> listAudits(
            @RequestParam(value = "status", required = false, defaultValue = "REVIEWING") String status,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize,
            @RequestParam(value = "keyword", required = false) String keyword) {
        Roles.requireAdmin("audit:company");
        return Result.ok(companyAuditService.listAudits(status, page, pageSize, keyword));
    }

    /**
     * 审核详情（ADM-AUD-02）：{@code {company, qualFileUrls, audits}}；url 为 600s 预签名地址。
     */
    @GetMapping("/{companyId}")
    public Result<AuditDetailResponse> getAuditDetail(@PathVariable("companyId") long companyId) {
        Roles.requireAdmin("audit:company");
        return Result.ok(companyAuditService.getAuditDetail(companyId));
    }

    /**
     * 审核通过（ADM-AUD-03）：仅 REVIEWING（否则 30005）→ APPROVED；写审核记录并 Kafka 通知 owner。
     */
    @PostMapping("/{companyId}/approve")
    public Result<CompanyResponse> approve(@PathVariable("companyId") long companyId) {
        long adminUid = Roles.requireAdmin("audit:company");
        return Result.ok(companyAuditService.approve(companyId, adminUid));
    }

    /**
     * 审核驳回（ADM-AUD-03）：body {@code {reason}} 必填；仅 REVIEWING（否则 30005）→ REJECTED；
     * 写审核记录并 Kafka 通知 owner。
     */
    @PostMapping("/{companyId}/reject")
    public Result<CompanyResponse> reject(@PathVariable("companyId") long companyId,
                                          @Valid @RequestBody RejectRequest request) {
        long adminUid = Roles.requireAdmin("audit:company");
        return Result.ok(companyAuditService.reject(companyId, adminUid, request.reason()));
    }
}
