package com.zhipinyuntu.common.result;

import java.util.List;

/**
 * 统一分页响应体（DEV_STANDARDS §4.1）：
 * {@code {"total": n, "page": p, "pageSize": s, "items": [...]}}。
 *
 * <p>分页请求约定：{@code page} 从 1 起；{@code pageSize} 默认 10/20，最大 100。
 * 提供 {@link #clampPage(int)} / {@link #clampPageSize(int, int)} 统一做边界归一。</p>
 *
 * @param total    总条数
 * @param page     当前页码（从 1 起）
 * @param pageSize 每页条数
 * @param items    当前页数据
 * @param <T>      条目类型
 * @author zhipinyuntu
 */
public record PageResult<T>(long total, int page, int pageSize, List<T> items) {

    /** pageSize 上限。 */
    public static final int MAX_PAGE_SIZE = 100;

    public static <T> PageResult<T> of(long total, int page, int pageSize, List<T> items) {
        return new PageResult<>(total, page, pageSize, items == null ? List.of() : items);
    }

    /**
     * 页码归一：小于 1 一律按第 1 页处理。
     */
    public static int clampPage(int page) {
        return page < 1 ? 1 : page;
    }

    /**
     * pageSize 归一：小于 1 取默认值，超过上限截断为 {@link #MAX_PAGE_SIZE}。
     */
    public static int clampPageSize(int pageSize, int defaultSize) {
        if (pageSize < 1) {
            return defaultSize;
        }
        return Math.min(pageSize, MAX_PAGE_SIZE);
    }
}
