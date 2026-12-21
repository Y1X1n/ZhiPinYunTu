package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.RiskRulesResponse;
import com.zhipinyuntu.user.service.SystemConfigService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部风控规则接口（{@code @InternalApi} + X-Internal-Token，不要求 JWT；M7_CONTRACTS §2.4）。
 *
 * <p>供 job-service 提交发布时拉取风控规则与启用的敏感词库。</p>
 *
 * @author zhipinyuntu
 */
@InternalApi
@RestController
@RequestMapping("/api/user/internal/risk")
public class InternalRiskController {

    private final SystemConfigService systemConfigService;

    public InternalRiskController(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    /**
     * 敏感词规则：{@code {sensitiveEnabled, blockOnHigh, words: [{word, category, level}]}}（仅启用词，id ASC）。
     */
    @GetMapping("/sensitive-words")
    public Result<RiskRulesResponse> sensitiveWords() {
        return Result.ok(systemConfigService.internalRiskRules());
    }
}
