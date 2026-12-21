package com.zhipinyuntu.user.dto;

import java.util.List;

/**
 * 管理端数据字典列表响应（GET /api/user/admin/system/dicts，M7_CONTRACTS §2.2）。
 *
 * @param types 固定 5 类字典类型（按目录顺序）
 * @param items 字典项（按类型目录顺序，类内 sort_order ASC, id ASC）
 * @author zhipinyuntu
 */
public record DictListResponse(List<DictTypeItem> types, List<DictItemResponse> items) {
}
