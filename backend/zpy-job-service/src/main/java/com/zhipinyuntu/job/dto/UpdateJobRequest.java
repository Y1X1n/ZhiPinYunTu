package com.zhipinyuntu.job.dto;

import com.zhipinyuntu.job.domain.JobProfile;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/**
 * 更新职位请求（PUT /api/job/jobs/{id}，仅 DRAFT / REJECTED 可编辑，M1_CONTRACTS §4）。
 *
 * <p>可改全部字段（含 {@code description} 与 {@code profile}）；整体覆盖，未传的可选字段置空。</p>
 */
public record UpdateJobRequest(
        @NotBlank(message = "职位名称不能为空")
        @Size(max = 200, message = "职位名称过长")
        String title,

        @Size(max = 50, message = "职位类别过长")
        String category,

        @NotBlank(message = "工作城市不能为空")
        @Size(max = 50, message = "城市过长")
        String city,

        @Size(max = 20, message = "工作类型过长")
        String workType,

        @Min(value = 0, message = "薪资下限不能为负")
        Integer salaryMin,

        @Min(value = 0, message = "薪资上限不能为负")
        Integer salaryMax,

        Boolean salaryNegotiable,

        @Size(max = 50, message = "经验要求过长")
        String experience,

        @Size(max = 50, message = "学历要求过长")
        String education,

        @Min(value = 1, message = "招聘人数至少为 1")
        Integer headcount,

        LocalDate deadline,

        String description,

        JobProfile profile) {
}
