package com.zhipinyuntu.resume.controller;

import com.zhipinyuntu.common.result.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 简历服务健康检查（M0 骨架占位，非业务接口）。
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/resume")
public class HealthController {

    @GetMapping("/health")
    public Result<Map<String, String>> health() {
        return Result.ok(Map.of("service", "zpy-resume-service", "status", "UP"));
    }
}
