package com.zhipinyuntu.job.controller;

import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.job.dto.ApplyCountResponse;
import com.zhipinyuntu.job.dto.JobSnapshotResponse;
import com.zhipinyuntu.job.service.JobInternalService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 职位服务内部接口（@InternalApi + X-Internal-Token，直连服务端口，不经网关；M1_CONTRACTS §4）。
 *
 * @author zhipinyuntu
 */
@InternalApi
@RestController
@RequestMapping("/api/job/internal")
public class JobInternalController {

    private final JobInternalService jobInternalService;

    public JobInternalController(JobInternalService jobInternalService) {
        this.jobInternalService = jobInternalService;
    }

    /**
     * 完整职位快照（不分状态）；不存在 → 40010。
     */
    @GetMapping("/jobs/{id}")
    public Result<JobSnapshotResponse> getSnapshot(@PathVariable("id") long id) {
        return Result.ok(jobInternalService.getSnapshot(id));
    }

    /**
     * 投递数 +1；不存在 → 40010；返回 {@code {id, applyCount}}。
     */
    @PostMapping("/jobs/{id}/apply-count")
    public Result<ApplyCountResponse> incrementApplyCount(@PathVariable("id") long id) {
        return Result.ok(jobInternalService.incrementApplyCount(id));
    }
}
