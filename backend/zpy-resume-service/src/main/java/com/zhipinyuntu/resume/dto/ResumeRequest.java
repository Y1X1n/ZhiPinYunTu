package com.zhipinyuntu.resume.dto;

import com.zhipinyuntu.resume.domain.Attachment;
import com.zhipinyuntu.resume.domain.BasicInfo;
import com.zhipinyuntu.resume.domain.Education;
import com.zhipinyuntu.resume.domain.Experience;
import com.zhipinyuntu.resume.domain.Intent;
import com.zhipinyuntu.resume.domain.Project;

import java.util.List;

/**
 * 创建 / 更新简历请求体（M1_CONTRACTS §5：简历中除 {@code _id/userId/isDefault} 外字段）。
 *
 * <p>未提供的列表字段按空列表保存、{@code selfEvaluation} 缺省为空串；未知字段（如前端回传的
 * {@code lastDiagnosis/diagnosedAt}）由 Jackson 忽略，不会覆盖服务端保存的诊断结果。</p>
 *
 * <p>M4_CONTRACTS §2：{@code visibility} 不随创建 / 更新生效——创建一律默认
 * {@code APPLICATIONS_ONLY}，更新保留服务器原值（请求体带或不带、合法或非法均忽略），
 * 修改可见性必须走 {@code PUT /api/resume/resumes/{id}/visibility}。该字段仅为显式承接请求体
 * 并忽略而保留，便于测试与阅读。</p>
 *
 * @author zhipinyuntu
 */
public record ResumeRequest(
        BasicInfo basic,
        Intent intent,
        List<Education> educations,
        List<Experience> experiences,
        List<Project> projects,
        List<String> skills,
        String selfEvaluation,
        Attachment attachment,
        String visibility) {
}
