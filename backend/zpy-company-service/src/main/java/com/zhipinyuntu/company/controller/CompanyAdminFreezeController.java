package com.zhipinyuntu.company.controller;

import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.company.dto.CompanyResponse;
import com.zhipinyuntu.company.dto.FreezeRequest;
import com.zhipinyuntu.company.service.CompanyFreezeService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端企业冻结 / 解冻接口（ADM-USR-04，M6_CONTRACTS §3 `/api/company/admin/companies`）。
 *
 * <p>全部要求 role=ADMIN 且具备权限点 {@code audit:company}（不符合或缺少权限点 20003）；企业不存在 30003；操作幂等。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/company/admin/companies")
public class CompanyAdminFreezeController {

    private final CompanyFreezeService companyFreezeService;

    public CompanyAdminFreezeController(CompanyFreezeService companyFreezeService) {
        this.companyFreezeService = companyFreezeService;
    }

    /**
     * 冻结企业：body {@code {reason?}} 选填；置 frozen=true 并通知 owner（COMPANY_FROZEN）；返回公司对象。
     */
    @PostMapping("/{companyId}/freeze")
    public Result<CompanyResponse> freeze(@PathVariable("companyId") long companyId,
                                          @Valid @RequestBody(required = false) FreezeRequest request) {
        Roles.requireAdmin("audit:company");
        return Result.ok(companyFreezeService.freeze(companyId, request == null ? null : request.reason()));
    }

    /**
     * 解冻企业：置 frozen=false 并清空冻结信息，通知 owner（COMPANY_UNFROZEN）；返回公司对象。
     */
    @PostMapping("/{companyId}/unfreeze")
    public Result<CompanyResponse> unfreeze(@PathVariable("companyId") long companyId) {
        Roles.requireAdmin("audit:company");
        return Result.ok(companyFreezeService.unfreeze(companyId));
    }
}
