package com.zhipinyuntu.application.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 当前题视图（M2_CONTRACTS §1.3）：{@code {index, text, dimension, followupQuestion?}}。
 *
 * <p>{@code followupQuestion} 仅在当前题已答主问题且待答追问时出现。</p>
 *
 * @author zhipinyuntu
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CurrentQuestionView(
        int index,
        String text,
        String dimension,
        String followupQuestion) {

    public CurrentQuestionView(int index, String text, String dimension) {
        this(index, text, dimension, null);
    }
}
