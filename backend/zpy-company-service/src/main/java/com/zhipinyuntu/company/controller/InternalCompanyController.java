package com.zhipinyuntu.company.controller;

import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.company.dto.CompanyStatusResponse;
import com.zhipinyuntu.company.service.CompanyService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部企业状态查询接口（{@code @InternalApi} + X-Internal-Token，直连服务端口不经网关；M6_CONTRACTS §3）。
 *
 * <p>供 job-service 在职位重新对外可见前按企业 id 校验冻结状态：HR 恢复招聘已有 Authorization 可经
 * {@code /api/company/companies/mine} 取企业；而管理端审核通过没有企业 Authorization 头，
 * 需按 {@code job.company_id} 反查，故提供本接口。鉴权由 {@code AuthInterceptor} 的 {@code @InternalApi}
 * 规则保证（类级注解，请求头 {@code X-Internal-Token} 不匹配 → HTTP 403 / 20003）。</p>
 *
 * @author zhipinyuntu
 */
@InternalApi
@RestController
@RequestMapping("/api/company/internal")
public class InternalCompanyController {

    private final CompanyService companyService;

    public InternalCompanyController(CompanyService companyService) {
        this.companyService = companyService;
    }

    /**
     * 按 id 查询企业状态：返回 {@code {id, name, industry, certStatus, frozen}}（不按认证状态 / 冻结过滤）；
     * 企业不存在 → 30003。
     */
    @GetMapping("/companies/{id}")
    public Result<CompanyStatusResponse> getCompanyStatus(@PathVariable("id") long id) {
        return Result.ok(companyService.getInternalStatus(id));
    }
}
