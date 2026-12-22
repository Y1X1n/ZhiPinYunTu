package com.zhipinyuntu.talent.controller.kb;

import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.rulecfg.RuleConfigService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/talent/rules")
public class RuleConfigController {

    private final RuleConfigService ruleConfigService;

    public RuleConfigController(RuleConfigService ruleConfigService) {
        this.ruleConfigService = ruleConfigService;
    }

    @GetMapping
    public Result<List<Map<String, Object>>> listRules(@RequestParam(required = false) String ruleSet) {
        return Result.ok(ruleConfigService.listRules(ruleSet));
    }

    @PostMapping
    public Result<Map<String, Object>> createRule(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(ruleConfigService.createRule(body));
    }

    @PutMapping("/{id}")
    public Result<Map<String, Object>> updateRule(@PathVariable long id,
                                                 @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(ruleConfigService.updateRule(id, body));
    }

    @PostMapping("/{id}/trial-run")
    public Result<Map<String, Object>> trialRun(@PathVariable long id,
                                               @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(ruleConfigService.trialRun(id, body));
    }

    @PostMapping("/{id}/publish")
    public Result<Map<String, Object>> publishRule(@PathVariable long id,
                                                  @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(ruleConfigService.publishRule(id, body));
    }
}
