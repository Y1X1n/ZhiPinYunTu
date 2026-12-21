package com.zhipinyuntu.user.dto;

/**
 * 字典类型条目（GET /api/user/admin/system/dicts，M7_CONTRACTS §2.2）。
 *
 * @param type 类型编码（job_category / industry / city / education / experience）
 * @param name 类型名称
 * @author zhipinyuntu
 */
public record DictTypeItem(String type, String name) {
}
