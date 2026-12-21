package com.zhipinyuntu.user.dto;

/**
 * 修改管理员状态请求（POST /api/user/admin/admins/{id}/status，M7_CONTRACTS §1.2）。
 *
 * @param status 目标状态（ACTIVE / DISABLED）
 * @author zhipinyuntu
 */
public record UpdateAdminStatusRequest(String status) {
}
