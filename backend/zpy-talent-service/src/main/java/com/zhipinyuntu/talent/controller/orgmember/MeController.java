package com.zhipinyuntu.talent.controller.orgmember;

import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.orgmember.MeContextService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/talent/me")
public class MeController {

    private final MeContextService meContextService;

    public MeController(MeContextService meContextService) {
        this.meContextService = meContextService;
    }

    @GetMapping("/context")
    public Result<Map<String, Object>> context() {
        return Result.ok(meContextService.context());
    }

    @PostMapping("/initialize-owner")
    public Result<Map<String, Object>> initializeOwner(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(meContextService.initializeOwner());
    }
}
