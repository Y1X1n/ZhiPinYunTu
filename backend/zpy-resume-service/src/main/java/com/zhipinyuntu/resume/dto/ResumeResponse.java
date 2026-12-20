package com.zhipinyuntu.resume.dto;

import com.zhipinyuntu.resume.domain.Attachment;
import com.zhipinyuntu.resume.domain.BasicInfo;
import com.zhipinyuntu.resume.domain.Education;
import com.zhipinyuntu.resume.domain.Experience;
import com.zhipinyuntu.resume.domain.Intent;
import com.zhipinyuntu.resume.domain.Project;
import com.zhipinyuntu.resume.domain.ResumeDocument;
import com.zhipinyuntu.resume.domain.ResumeVisibility;

import java.util.List;
import java.util.Map;

/**
 * 简历响应体（M1_CONTRACTS §5：Mongo {@code _id} 输出为 {@code id}；M4_CONTRACTS §2 增加 {@code visibility}）。
 *
 * <p>{@code visibility} 恒为规范枚举名：历史文档缺省 / 为空 / 未知值输出 {@code APPLICATIONS_ONLY}。</p>
 *
 * @author zhipinyuntu
 */
public record ResumeResponse(
        String id,
        long userId,
        boolean isDefault,
        String visibility,
        BasicInfo basic,
        Intent intent,
        List<Education> educations,
        List<Experience> experiences,
        List<Project> projects,
        List<String> skills,
        String selfEvaluation,
        Attachment attachment,
        Map<String, Object> lastDiagnosis,
        String diagnosedAt,
        String createdAt,
        String updatedAt) {

    public static ResumeResponse from(ResumeDocument doc) {
        return new ResumeResponse(
                doc.getId(),
                doc.getUserId(),
                doc.getIsDefault(),
                ResumeVisibility.normalize(doc.getVisibility()),
                doc.getBasic(),
                doc.getIntent(),
                doc.getEducations() == null ? List.of() : doc.getEducations(),
                doc.getExperiences() == null ? List.of() : doc.getExperiences(),
                doc.getProjects() == null ? List.of() : doc.getProjects(),
                doc.getSkills() == null ? List.of() : doc.getSkills(),
                doc.getSelfEvaluation() == null ? "" : doc.getSelfEvaluation(),
                doc.getAttachment(),
                doc.getLastDiagnosis(),
                doc.getDiagnosedAt(),
                doc.getCreatedAt(),
                doc.getUpdatedAt());
    }
}
