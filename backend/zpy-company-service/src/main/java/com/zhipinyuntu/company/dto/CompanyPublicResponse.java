package com.zhipinyuntu.company.dto;

import com.zhipinyuntu.company.domain.Company;

/**
 * 企业主页（公开接口，仅 APPROVED 可见）：{@code {id,name,industry,scale,city,address,description,logoUrl}}。
 */
public record CompanyPublicResponse(
        long id,
        String name,
        String industry,
        String scale,
        String city,
        String address,
        String description,
        String logoUrl) {

    public static CompanyPublicResponse from(Company c) {
        return new CompanyPublicResponse(c.id(), c.name(), c.industry(), c.scale(),
                c.city(), c.address(), c.description(), c.logoUrl());
    }
}
