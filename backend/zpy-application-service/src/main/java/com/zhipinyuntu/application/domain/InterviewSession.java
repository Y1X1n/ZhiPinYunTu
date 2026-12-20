package com.zhipinyuntu.application.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * AI 面试会话文档（MongoDB 集合 {@code interview_sessions}，{@code _id} = string 形式的 inviteId；
 * M2_CONTRACTS §1.2）。
 *
 * <p>结构：{@code {_id, inviteId, applicationId, status, items:[{index, question, dimension, answer,
 * followupQuestion, followupAnswer, audioKeys}], currentIndex, startedAt, completedAt, itemScores, report}}。
 * 时间字段以 ISO-8601 带时区字符串存储（与其他服务响应格式一致）。</p>
 *
 * @author zhipinyuntu
 */
@Document(collection = "interview_sessions")
public class InterviewSession {

    /** 会话主键（string 形式的 inviteId，Mongo {@code _id}）。 */
    @Id
    private String id;

    /** 邀约 id（数值形式）。 */
    private Long inviteId;

    /** 投递 id。 */
    private Long applicationId;

    /** 会话状态：IN_PROGRESS / COMPLETED / EXPIRED。 */
    private String status;

    /** 逐题作答记录。 */
    private List<InterviewSessionItem> items = new ArrayList<>();

    /** 当前题号（0 起；完成后等于题目总数）。 */
    private Integer currentIndex;

    /** 开始作答时间（ISO-8601 字符串）。 */
    private String startedAt;

    /** 完成时间（ISO-8601 字符串，未完成为 null）。 */
    private String completedAt;

    /** 逐题评分（hub-service 回写）：[{index, dimension, score, comment, coveredPoints}]。 */
    private List<Map<String, Object>> itemScores;

    /** 评估报告（hub-service 回写，AI-INT-04 返回结构原样保存）。 */
    private Map<String, Object> report;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public Long getInviteId() {
        return inviteId;
    }

    public void setInviteId(Long inviteId) {
        this.inviteId = inviteId;
    }

    public Long getApplicationId() {
        return applicationId;
    }

    public void setApplicationId(Long applicationId) {
        this.applicationId = applicationId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public List<InterviewSessionItem> getItems() {
        return items;
    }

    public void setItems(List<InterviewSessionItem> items) {
        this.items = items;
    }

    public Integer getCurrentIndex() {
        return currentIndex;
    }

    public void setCurrentIndex(Integer currentIndex) {
        this.currentIndex = currentIndex;
    }

    public String getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(String startedAt) {
        this.startedAt = startedAt;
    }

    public String getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(String completedAt) {
        this.completedAt = completedAt;
    }

    public List<Map<String, Object>> getItemScores() {
        return itemScores;
    }

    public void setItemScores(List<Map<String, Object>> itemScores) {
        this.itemScores = itemScores;
    }

    public Map<String, Object> getReport() {
        return report;
    }

    public void setReport(Map<String, Object> report) {
        this.report = report;
    }
}
