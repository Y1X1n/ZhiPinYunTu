package com.zhipinyuntu.application.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 会话逐题问答明细（HR 报告页展示用；M2_CONTRACTS §1.2 Mongo interview_sessions.items 子集）。
 *
 * @author zhipinyuntu
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SessionItemView(
        Integer index,
        String question,
        String dimension,
        String answer,
        String followupQuestion,
        String followupAnswer) {

    public static SessionItemView of(Integer index, String question, String dimension, String answer,
                                     String followupQuestion, String followupAnswer) {
        return new SessionItemView(index, question, dimension, answer, followupQuestion, followupAnswer);
    }
}
