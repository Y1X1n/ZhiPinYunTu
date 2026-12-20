package com.zhipinyuntu.analytics.dto;

import java.util.List;

/**
 * AI 招聘分析洞察（{@code POST /api/analytics/hr/insight} / {@code POST /api/analytics/admin/insight}，
 * M3_CONTRACTS §2 / §5 AI-ANL-01 响应 {@code data}）。
 *
 * @param summary     总体结论（中文、简洁可执行）
 * @param highlights  亮点（2-5 条）
 * @param suggestions 建议（2-5 条）
 * @author zhipinyuntu
 */
public record InsightResponse(String summary, List<String> highlights, List<String> suggestions) {
}
