package com.zhipinyuntu.notify.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 标记已读响应：{@code {id, isRead:true}}。
 */
public record ReadResponse(long id, @JsonProperty("isRead") boolean isRead) {
}
