package com.zhipinyuntu.fair.controller;

import com.zhipinyuntu.common.auth.PublicApi;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.fair.dto.FairDetailResponse;
import com.zhipinyuntu.fair.dto.FairListItem;
import com.zhipinyuntu.fair.service.FairService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 招聘会公开接口（M3_CONTRACTS §1 `/api/fair` 公开部分，{@link PublicApi} 免登录）。
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/fair")
public class FairPublicController {

    private final FairService fairService;

    public FairPublicController(FairService fairService) {
        this.fairService = fairService;
    }

    /**
     * 公开招聘会分页列表（H5 招聘会列表 / HR 招聘会列表）：仅 PUBLISHED，start_at DESC；
     * {@code type} 可选（CAMPUS / SOCIAL）；items 含 companyCount=APPROVED 参展企业数。
     */
    @PublicApi
    @GetMapping("/fairs")
    public Result<PageResult<FairListItem>> listFairs(
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        return Result.ok(fairService.listPublicFairs(type, page, pageSize));
    }

    /**
     * 公开招聘会详情（H5 招聘会详情）：仅 PUBLISHED（否则 42001）；含 APPROVED 参展企业 companies 与
     * 已关联且 job-service 快照 status=PUBLISHED 的职位 jobs（快照调用失败跳过，不阻塞）。
     */
    @PublicApi
    @GetMapping("/fairs/{id}")
    public Result<FairDetailResponse> getFairDetail(@PathVariable("id") long id) {
        return Result.ok(fairService.getPublicFairDetail(id));
    }
}
