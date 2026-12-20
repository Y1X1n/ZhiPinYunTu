package com.zhipinyuntu.resume.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 简历文档（MongoDB 集合 {@code resumes}，M1_CONTRACTS §5）。
 *
 * <p>{@code _id} 使用 UUID 字符串；时间字段以 ISO-8601 带时区字符串存储（与其他服务响应格式一致）。
 * 响应序列化由 {@code ResumeResponse} 完成（{@code _id} 输出为 {@code id}）。</p>
 *
 * @author zhipinyuntu
 */
@Document(collection = "resumes")
public class ResumeDocument {

    /** 简历主键（UUID 字符串，Mongo {@code _id}）。 */
    @Id
    private String id;

    /** 所属求职者 uid。 */
    private long userId;

    /** 是否默认简历（首份自动默认）；字段名与契约 JSON 一致为 {@code isDefault}。 */
    @Field("isDefault")
    private boolean isDefault;

    /**
     * 简历可见性（M4_CONTRACTS §2）：{@code APPLICATIONS_ONLY} | {@code OPEN_TO_RECOMMEND}。
     * 历史文档缺省 / 为空一律视同 {@code APPLICATIONS_ONLY}（见 {@link ResumeVisibility#normalize(String)}）。
     */
    private String visibility;

    private BasicInfo basic;
    private Intent intent;
    private List<Education> educations = new ArrayList<>();
    private List<Experience> experiences = new ArrayList<>();
    private List<Project> projects = new ArrayList<>();
    private List<String> skills = new ArrayList<>();
    private String selfEvaluation;
    private Attachment attachment;
    /** 最近一次 AI 诊断结果（AI-PRS-02 返回结构原样保存）。 */
    private Map<String, Object> lastDiagnosis;
    private String diagnosedAt;
    private String createdAt;
    private String updatedAt;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public long getUserId() {
        return userId;
    }

    public void setUserId(long userId) {
        this.userId = userId;
    }

    public boolean getIsDefault() {
        return isDefault;
    }

    public void setIsDefault(boolean isDefault) {
        this.isDefault = isDefault;
    }

    public String getVisibility() {
        return visibility;
    }

    public void setVisibility(String visibility) {
        this.visibility = visibility;
    }

    public BasicInfo getBasic() {
        return basic;
    }

    public void setBasic(BasicInfo basic) {
        this.basic = basic;
    }

    public Intent getIntent() {
        return intent;
    }

    public void setIntent(Intent intent) {
        this.intent = intent;
    }

    public List<Education> getEducations() {
        return educations;
    }

    public void setEducations(List<Education> educations) {
        this.educations = educations;
    }

    public List<Experience> getExperiences() {
        return experiences;
    }

    public void setExperiences(List<Experience> experiences) {
        this.experiences = experiences;
    }

    public List<Project> getProjects() {
        return projects;
    }

    public void setProjects(List<Project> projects) {
        this.projects = projects;
    }

    public List<String> getSkills() {
        return skills;
    }

    public void setSkills(List<String> skills) {
        this.skills = skills;
    }

    public String getSelfEvaluation() {
        return selfEvaluation;
    }

    public void setSelfEvaluation(String selfEvaluation) {
        this.selfEvaluation = selfEvaluation;
    }

    public Attachment getAttachment() {
        return attachment;
    }

    public void setAttachment(Attachment attachment) {
        this.attachment = attachment;
    }

    public Map<String, Object> getLastDiagnosis() {
        return lastDiagnosis;
    }

    public void setLastDiagnosis(Map<String, Object> lastDiagnosis) {
        this.lastDiagnosis = lastDiagnosis;
    }

    public String getDiagnosedAt() {
        return diagnosedAt;
    }

    public void setDiagnosedAt(String diagnosedAt) {
        this.diagnosedAt = diagnosedAt;
    }

    public String getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(String createdAt) {
        this.createdAt = createdAt;
    }

    public String getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(String updatedAt) {
        this.updatedAt = updatedAt;
    }
}
