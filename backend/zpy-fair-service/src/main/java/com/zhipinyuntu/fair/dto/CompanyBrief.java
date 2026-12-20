package com.zhipinyuntu.fair.dto;

/**
 * 参展企业（GET /api/fair/fairs/{id} 的 companies 项，M3_CONTRACTS §1）。
 *
 * @param companyId   企业 id
 * @param companyName 企业名称（报名时快照）
 * @author zhipinyuntu
 */
public record CompanyBrief(long companyId, String companyName) {
}
