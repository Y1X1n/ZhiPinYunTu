package com.zhipinyuntu.notify.dto;

import java.util.List;

/**
 * 更新通知偏好请求体（M8_CONTRACTS §3.2）：{@code {items:[{category, enabled}]}}（1–5 项）。
 *
 * <p>{@code enabled} 使用包装类型以便区分「未传」与 {@code false}（未传 → 10002）。</p>
 *
 * @param items 偏好项列表
 */
public record PreferencesUpdateRequest(List<Item> items) {

    /**
     * 单个偏好项。
     *
     * @param category 分类码
     * @param enabled  是否启用（必填布尔）
     */
    public record Item(String category, Boolean enabled) {
    }
}
