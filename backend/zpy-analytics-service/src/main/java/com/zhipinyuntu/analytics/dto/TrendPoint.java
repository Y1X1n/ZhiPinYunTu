package com.zhipinyuntu.analytics.dto;

/**
 * 近 7 天趋势点（HR 数据看板）。
 *
 * @param date         日期（Asia/Shanghai，{@code YYYY-MM-DD}）
 * @param applications 当日新增投递数
 * @author zhipinyuntu
 */
public record TrendPoint(String date, long applications) {
}
