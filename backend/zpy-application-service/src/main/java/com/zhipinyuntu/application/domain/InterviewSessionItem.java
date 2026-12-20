package com.zhipinyuntu.application.domain;

import java.util.List;

/**
 * 面试会话中的单题作答记录（MongoDB {@code interview_sessions.items[]}；M2_CONTRACTS §1.2）。
 *
 * @author zhipinyuntu
 */
public class InterviewSessionItem {

    /** 题号（0 起连续）。 */
    private Integer index;
    /** 题目文本。 */
    private String question;
    /** 考察维度。 */
    private String dimension;
    /** 主问题回答（未作答为 null）。 */
    private String answer;
    /** AI 追问（未触发追问为 null）。 */
    private String followupQuestion;
    /** 追问回答（未作答为 null）。 */
    private String followupAnswer;
    /** 本题语音留存的 S3 key 列表（可空）。 */
    private List<String> audioKeys;

    public InterviewSessionItem() {
    }

    public InterviewSessionItem(Integer index, String question, String dimension, String answer,
                                String followupQuestion, String followupAnswer, List<String> audioKeys) {
        this.index = index;
        this.question = question;
        this.dimension = dimension;
        this.answer = answer;
        this.followupQuestion = followupQuestion;
        this.followupAnswer = followupAnswer;
        this.audioKeys = audioKeys;
    }

    public Integer getIndex() {
        return index;
    }

    public void setIndex(Integer index) {
        this.index = index;
    }

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public String getDimension() {
        return dimension;
    }

    public void setDimension(String dimension) {
        this.dimension = dimension;
    }

    public String getAnswer() {
        return answer;
    }

    public void setAnswer(String answer) {
        this.answer = answer;
    }

    public String getFollowupQuestion() {
        return followupQuestion;
    }

    public void setFollowupQuestion(String followupQuestion) {
        this.followupQuestion = followupQuestion;
    }

    public String getFollowupAnswer() {
        return followupAnswer;
    }

    public void setFollowupAnswer(String followupAnswer) {
        this.followupAnswer = followupAnswer;
    }

    public List<String> getAudioKeys() {
        return audioKeys;
    }

    public void setAudioKeys(List<String> audioKeys) {
        this.audioKeys = audioKeys;
    }
}
