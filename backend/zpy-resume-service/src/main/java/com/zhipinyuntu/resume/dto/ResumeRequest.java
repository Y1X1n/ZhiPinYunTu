package com.zhipinyuntu.resume.dto;

import com.zhipinyuntu.resume.domain.Attachment;
import com.zhipinyuntu.resume.domain.BasicInfo;
import com.zhipinyuntu.resume.domain.Education;
import com.zhipinyuntu.resume.domain.Experience;
import com.zhipinyuntu.resume.domain.Intent;
import com.zhipinyuntu.resume.domain.Project;

import java.util.List;

/**
 * 创建 / 更新简历请求体（M1_CONTRACTS §5：简历中除 {@code _id/userId/isDefault} 外的字段）。
 *
 * <p>未提供的列表字段按空列表保存、{@code selfEvaluation} 缺省为空串；未知字段（如前端回传的
 * {@code lastDiagnosis/diagnosedAt}）由 Jackson 忽略，不会覆盖服务端保存的诊断结果。</p>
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
        Attachment attachment) {
}
