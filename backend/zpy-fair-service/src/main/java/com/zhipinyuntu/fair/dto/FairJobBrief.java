package com.zhipinyuntu.fair.dto;

/**
 * 公开招聘会详情中的关联职位（GET /api/fair/fairs/{id} 的 jobs 项，M3_CONTRACTS §1）。
 *
 * <p>字段与 H5 JobCard 对齐（id/title/companyName/city/category/workType/salaryMin/salaryMax/
 * salaryNegotiable/experience/education）。</p>
 *
 * @param id               职位 id
 * @param title            职位名称
 * @param companyName      企业名称
 * @param city             城市
 * @param category         职位类别
 * @param workType         工作类型
 * @param salaryMin        薪资下限
 * @param salaryMax        薪资上限
 * @param salaryNegotiable 是否面议
 * @param experience       经验要求
 * @param education        学历要求
 * @author zhipinyuntu
 */
public record FairJobBrief(
        long id,
        String title,
        String companyName,
        String city,
        String category,
        String workType,
        Integer salaryMin,
        Integer salaryMax,
        boolean salaryNegotiable,
        String experience,
        String education) {
}
