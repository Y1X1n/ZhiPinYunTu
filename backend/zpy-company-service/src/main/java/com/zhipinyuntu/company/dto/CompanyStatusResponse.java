package com.zhipinyuntu.company.dto;

import com.zhipinyuntu.company.domain.Company;

/**
 * 内部按 id 查询企业状态响应（{@code GET /api/company/internal/companies/{id}}，供 job-service 在
 * 管理端审核通过 / 恢复招聘前校验企业是否已冻结，M6_CONTRACTS §3）。
 *
 * <p>与公开主页不同：不按 APPROVED / 未冻结过滤，任意认证状态均如实返回；仅暴露状态判断所需最小字段
 * （不含资质文件、审核信息等）。{@code name} / {@code industry} 可能为 {@code null}。</p>
 *
 * @param id         企业 id
 * @param name       企业名称
 * @param industry   所属行业
 * @param certStatus 认证状态（DRAFT / REVIEWING / APPROVED / REJECTED）
 * @param frozen     是否已冻结
 * @author zhipinyuntu
 */
public record CompanyStatusResponse(
        long id,
        String name,
        String industry,
        String certStatus,
        boolean frozen) {

    public static CompanyStatusResponse from(Company company) {
        return new CompanyStatusResponse(
                company.id(),
                company.name(),
                company.industry(),
                company.certStatus().name(),
                company.frozen());
    }
}
