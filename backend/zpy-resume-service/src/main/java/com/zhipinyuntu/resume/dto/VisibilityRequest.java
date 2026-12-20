package com.zhipinyuntu.resume.dto;

/**
 * 设置简历可见性请求体（M4_CONTRACTS §2）：{@code {visibility: "APPLICATIONS_ONLY"|"OPEN_TO_RECOMMEND"}}。
 *
 * @author zhipinyuntu
 */
public record VisibilityRequest(String visibility) {
}
