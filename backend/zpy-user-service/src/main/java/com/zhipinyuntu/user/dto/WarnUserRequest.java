package com.zhipinyuntu.user.dto;

/**
 * 管理端警告用户请求（M8）：原因去空白 1-200，否则 10002。
 *
 * @author zhipinyuntu
 */
public record WarnUserRequest(String reason) {
}
