package com.zhipinyuntu.user.dto;

/**
 * 批量新增敏感词响应（M7_CONTRACTS §2.4）：{@code {created, skipped}}。
 *
 * @param created 新增数量
 * @param skipped 跳过数量（请求内重复 + 库中已存在，大小写不敏感）
 * @author zhipinyuntu
 */
public record BatchSensitiveWordsResponse(int created, int skipped) {
}
