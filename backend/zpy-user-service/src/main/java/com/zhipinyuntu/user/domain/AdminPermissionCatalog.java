package com.zhipinyuntu.user.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理端权限点目录（M7_CONTRACTS §0.1）：10 个模块级权限点 + 通配 {@code *}。
 *
 * <p>顺序即接口返回顺序；自定义角色权限仅可取值于 {@link #PERMISSION_CODES}（不允许 {@code *}）。</p>
 *
 * @author zhipinyuntu
 */
public final class AdminPermissionCatalog {

    /** 全部权限通配符。 */
    public static final String ALL = "*";

    /** 权限点目录（按 §0.1 顺序）。 */
    public static final List<AdminPermissionItem> PERMISSIONS = List.of(
            new AdminPermissionItem("dashboard:view", "数据总览", "总览"),
            new AdminPermissionItem("analytics:view", "数据报表", "总览"),
            new AdminPermissionItem("audit:company", "认证审核", "审核与风控"),
            new AdminPermissionItem("review:content", "内容风控", "审核与风控"),
            new AdminPermissionItem("report:handle", "举报处理", "审核与风控"),
            new AdminPermissionItem("fair:manage", "招聘会管理", "审核与风控"),
            new AdminPermissionItem("user:manage", "用户管理", "用户与系统"),
            new AdminPermissionItem("admin:manage", "管理员与角色", "用户与系统"),
            new AdminPermissionItem("log:view", "操作日志", "用户与系统"),
            new AdminPermissionItem("system:manage", "系统配置", "用户与系统"));

    /** 合法权限点 code 集合（不含 {@code *}）。 */
    public static final List<String> PERMISSION_CODES = PERMISSIONS.stream()
            .map(AdminPermissionItem::code)
            .toList();

    /** 字典类型目录（固定 5 类，顺序即接口返回顺序；M7_CONTRACTS §2.1）。 */
    public static final Map<String, String> DICT_TYPES = createDictTypes();

    private AdminPermissionCatalog() {
    }

    /** 权限点条目（code / 名称 / 分组）。 */
    public record AdminPermissionItem(String code, String name, String group) {
    }

    private static Map<String, String> createDictTypes() {
        Map<String, String> types = new LinkedHashMap<>();
        types.put("job_category", "职位类别");
        types.put("industry", "行业");
        types.put("city", "城市");
        types.put("education", "学历");
        types.put("experience", "经验");
        return java.util.Collections.unmodifiableMap(types);
    }
}
