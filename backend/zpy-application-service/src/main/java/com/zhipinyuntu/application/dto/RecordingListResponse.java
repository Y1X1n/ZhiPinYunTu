package com.zhipinyuntu.application.dto;

import java.util.List;

/**
 * 面试录音列表响应（M8_CONTRACTS §7 GET /api/application/interviews/{inviteId}/recordings）。
 *
 * <p>{@code {inviteId, items:[{index, questionIndex, question, recordings:[{key, fileName, contentType}]}]}}：
 * 仅返回 Mongo 会话 items 中 {@code audioKeys} 非空的题目；无会话 / 无录音时 {@code items} 为空数组。</p>
 *
 * @param inviteId 邀约 id
 * @param items    有录音的题目列表
 * @author zhipinyuntu
 */
public record RecordingListResponse(long inviteId, List<Item> items) {

    /**
     * 单题录音分组：{@code index} 与 {@code questionIndex} 均取会话 item 的 index（M8_CONTRACTS §7）。
     */
    public record Item(Integer index, Integer questionIndex, String question, List<Recording> recordings) {
    }

    /**
     * 单条录音对象：{@code fileName} 取 key 最后一段；{@code contentType} 按扩展名映射（缺省 octet-stream）。
     */
    public record Recording(String key, String fileName, String contentType) {
    }
}
