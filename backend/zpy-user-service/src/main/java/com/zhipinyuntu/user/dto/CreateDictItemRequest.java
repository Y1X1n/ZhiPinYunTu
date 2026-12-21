package com.zhipinyuntu.user.dto;

/**
 * 新增字典项请求（POST /api/user/admin/system/dicts，M7_CONTRACTS §2.2）。
 *
 * @param type      字典类型（必填，5 类之一）
 * @param label     显示名称（必填，去空白 1-50）
 * @param sortOrder 排序值（可选，缺省取当前类型最大值 + 1）
 * @author zhipinyuntu
 */
public record CreateDictItemRequest(String type, String label, Integer sortOrder) {
}
