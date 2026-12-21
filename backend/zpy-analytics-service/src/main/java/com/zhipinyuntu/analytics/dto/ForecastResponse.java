package com.zhipinyuntu.analytics.dto;

import java.util.List;

/**
 * AI 趋势预测（{@code POST /api/analytics/hr/forecast} / {@code POST /api/analytics/admin/forecast}，
 * M8_CONTRACTS §4.2 / §10.2 响应 {@code data}，即 AI 服务 {@code POST /api/ai/analysis/forecast} 响应体原样）。
 *
 * @param summary               总体预测结论（中文）
 * @param demandTrend           需求趋势（level: RISING / STABLE / FALLING，score 0-100，reasons 2-4 条）
 * @param recruitmentDifficulty 招聘难度（level: LOW / MEDIUM / HIGH，score 0-100，reasons 2-4 条）
 * @param timeToHire            预计到岗周期（estimatedDays ∈ [rangeMin, rangeMax]，basis 依据说明）
 * @param supplyGap             供需缺口（ratio 可为 null，conclusion 结论）
 * @param risks                 风险提示（2-5 条）
 * @param actions               建议行动（2-5 条）
 * @author zhipinyuntu
 */
public record ForecastResponse(
        String summary,
        Signal demandTrend,
        Signal recruitmentDifficulty,
        TimeToHire timeToHire,
        SupplyGap supplyGap,
        List<String> risks,
        List<String> actions) {

    /**
     * 趋势 / 难度信号。
     *
     * @param level   等级（需求趋势 RISING/STABLE/FALLING；招聘难度 LOW/MEDIUM/HIGH）
     * @param score   评分（0-100）
     * @param reasons 依据说明（2-4 条）
     */
    public record Signal(String level, int score, List<String> reasons) {
    }

    /**
     * 预计到岗周期。
     *
     * @param estimatedDays 预计天数
     * @param rangeMin      区间下限（≥1）
     * @param rangeMax      区间上限（≥rangeMin）
     * @param basis         推算依据
     */
    public record TimeToHire(int estimatedDays, int rangeMin, int rangeMax, String basis) {
    }

    /**
     * 供需缺口。
     *
     * @param ratio      供需比（可为 null）
     * @param conclusion 结论
     */
    public record SupplyGap(Double ratio, String conclusion) {
    }
}
