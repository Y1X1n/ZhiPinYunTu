package com.zhipinyuntu.company.dto;

import com.zhipinyuntu.company.domain.QualFile;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 新建 / 更新自己公司的请求体（PUT /api/company/companies/mine，M1_CONTRACTS §2）。
 *
 * <p>{@code logoUrl} / {@code qualFiles} 未传（null）时保留原值；传 {@code []} 可清空资质文件。</p>
 */
public record UpdateCompanyRequest(
        @NotBlank(message = "企业名称不能为空")
        @Size(max = 200, message = "企业名称过长")
        String name,
        @Size(max = 50, message = "统一社会信用代码过长")
        String creditCode,
        @Size(max = 100, message = "行业过长")
        String industry,
        @Size(max = 50, message = "规模过长")
        String scale,
        @Size(max = 50, message = "城市过长")
        String city,
        @Size(max = 300, message = "地址过长")
        String address,
        String description,
        @Size(max = 500, message = "Logo URL 过长")
        String logoUrl,
        List<QualFile> qualFiles) {
}
