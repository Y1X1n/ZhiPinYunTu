package com.zhipinyuntu.application.dto;

/**
 * 标记已读响应（M2_CONTRACTS §1.1 POST /api/application/conversations/{id}/read，{@code {updated: n}}）。
 *
 * @author zhipinyuntu
 */
public record ReadResponse(long updated) {
}
