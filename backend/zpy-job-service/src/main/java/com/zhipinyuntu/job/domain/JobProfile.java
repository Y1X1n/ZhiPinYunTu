package com.zhipinyuntu.job.domain;

import java.util.List;

/**
 * 岗位画像（职位 {@code profile} JSONB 结构，AI-JOB-01 输出，M1_CONTRACTS §4 / §8）。
 *
 * @param skills     技能标签
 * @param dimensions 能力维度（权重 0-1）
 * @param summary    画像摘要
 * @author zhipinyuntu
 */
public record JobProfile(List<String> skills, List<Dimension> dimensions, String summary) {

    /**
     * 能力维度。
     *
     * @param name        维度名称
     * @param weight      权重（0-1）
     * @param requirement 要求说明
     */
    public record Dimension(String name, Double weight, String requirement) {
    }
}
