package com.zhipinyuntu.application.dto;

/**
 * 语音转写响应（M2_CONTRACTS §1.3 POST /api/application/interviews/{inviteId}/transcribe：{@code {text, audioKey}}）。
 *
 * @param text     转写文本（前端拿到后照常调 /answers）
 * @param audioKey S3 留存 key（{@code interview/audio/{inviteId}/{uuid}.{ext}}；存储失败为 null，不阻塞）
 * @author zhipinyuntu
 */
public record TranscribeResponse(String text, String audioKey) {
}
