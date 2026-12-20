package com.zhipinyuntu.application.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 提交作答响应（M2_CONTRACTS §1.3）：
 *
 * <ul>
 *   <li>追问：{@code {action:"FOLLOW_UP", followupQuestion, currentIndex, total, answeredCount}}；</li>
 *   <li>推进未完成：{@code {action:"NEXT", completed:false, currentIndex, answeredCount, total,
 *       currentQuestion:{index, text, dimension}}}；</li>
 *   <li>完成：{@code {action:"NEXT", completed:true, currentIndex, total}}。</li>
 * </ul>
 *
 * <p>null 字段不输出。</p>
 *
 * @author zhipinyuntu
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AnswerResponse(
        String action,
        Boolean completed,
        String followupQuestion,
        Integer currentIndex,
        Integer answeredCount,
        Integer total,
        CurrentQuestionView currentQuestion) {

    public static AnswerResponse followUp(String followupQuestion, int currentIndex, int answeredCount, int total) {
        return new AnswerResponse("FOLLOW_UP", null, followupQuestion, currentIndex, answeredCount, total, null);
    }

    public static AnswerResponse nextIncomplete(int currentIndex, int answeredCount, int total,
                                                CurrentQuestionView currentQuestion) {
        return new AnswerResponse("NEXT", false, null, currentIndex, answeredCount, total, currentQuestion);
    }

    public static AnswerResponse completed(int currentIndex, int total) {
        return new AnswerResponse("NEXT", true, null, currentIndex, null, total, null);
    }
}
