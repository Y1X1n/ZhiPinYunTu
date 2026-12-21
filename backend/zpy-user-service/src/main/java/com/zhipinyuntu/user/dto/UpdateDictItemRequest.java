package com.zhipinyuntu.user.dto;

/**
 * 修改字典项请求（PUT /api/user/admin/system/dicts/{id}，M7_CONTRACTS §2.2）：部分更新，null 表示不修改。
 *
 * @param label     显示名称（可选，去空白 1-50）
 * @param sortOrder 排序值（可选）
 * @param enabled   是否启用（可选）
 * @author zhipinyuntu
 */
public record UpdateDictItemRequest(String label, Integer sortOrder, Boolean enabled) {
}
