package com.zhipinyuntu.resume.dto;

/**
 * 设置简历可见性返回体（M4_CONTRACTS §2）：{@code {id, visibility}}。
 *
 * @author zhipinyuntu
 */
public record VisibilityResponse(String id, String visibility) {
}
