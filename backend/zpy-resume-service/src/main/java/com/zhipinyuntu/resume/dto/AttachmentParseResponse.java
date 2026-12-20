package com.zhipinyuntu.resume.dto;

import java.util.Map;

/**
 * 附件简历解析响应（M1_CONTRACTS §5：{@code {fileKey, fileName, parsed:{...}}}，不落库）。
 *
 * @param fileKey  S3 对象 key（{@code resume/attachments/{uuid}.{ext}}）
 * @param fileName 原始文件名（去路径）
 * @param parsed   AI-PRS-01 解析出的结构化字段
 * @author zhipinyuntu
 */
public record AttachmentParseResponse(String fileKey, String fileName, Map<String, Object> parsed) {
}
