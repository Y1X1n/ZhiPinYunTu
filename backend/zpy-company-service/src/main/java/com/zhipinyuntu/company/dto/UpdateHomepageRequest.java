package com.zhipinyuntu.company.dto;

import jakarta.validation.constraints.Size;

/**
 * 企业主页展示信息更新请求体（PUT /api/company/companies/mine/homepage，M8_CONTRACTS §2 / HR-ENT-04）。
 *
 * <p>全部字段可选：传非 null 即覆盖对应列（不改 name / creditCode / 资质文件）；
 * 长度约束：description ≤ 2000、address ≤ 300、scale ≤ 50、industry ≤ 100、city ≤ 50、logoUrl ≤ 500。</p>
 */
public record UpdateHomepageRequest(
        @Size(max = 2000, message = "企业简介过长")
        String description,
        @Size(max = 500, message = "Logo URL 过长")
        String logoUrl,
        @Size(max = 300, message = "地址过长")
        String address,
        @Size(max = 50, message = "规模过长")
        String scale,
        @Size(max = 100, message = "行业过长")
        String industry,
        @Size(max = 50, message = "城市过长")
        String city) {
}
