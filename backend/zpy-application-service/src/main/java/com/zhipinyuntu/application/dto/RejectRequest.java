package com.zhipinyuntu.application.dto;

/**
 * 标记不合适请求（M1_CONTRACTS §6 POST /api/application/applications/{id}/reject，body {@code {remark?}}）。
 *
 * @param remark 备注（可选）
 * @author zhipinyuntu
 */
public record RejectRequest(String remark) {
}
