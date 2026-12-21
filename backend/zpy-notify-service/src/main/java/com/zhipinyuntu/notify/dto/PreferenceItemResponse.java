package com.zhipinyuntu.notify.dto;

/**
 * 通知偏好条目（NTF-06，M8_CONTRACTS §3.2）：{@code {category, name, description, enabled}}。
 *
 * @param category    分类码（APPLICATION / OFFER / MESSAGE / COMPANY / SYSTEM）
 * @param name        分类名称
 * @param description 分类说明
 * @param enabled     是否启用（无记录默认 true）
 */
public record PreferenceItemResponse(String category, String name, String description, boolean enabled) {
}
