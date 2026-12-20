package com.zhipinyuntu.job.controller;

import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.job.dto.FavoriteJobItem;
import com.zhipinyuntu.job.dto.FavoriteResponse;
import com.zhipinyuntu.job.service.JobFavoriteService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 收藏职位接口（M4_CONTRACTS §1，JS-JOB-07）：均要求登录（任意角色，未登录由 AuthInterceptor 返回 401 / 20001）。
 *
 * <ul>
 *   <li>{@code POST /api/job/jobs/{jobId}/favorite}：职位不存在 40010；非 PUBLISHED 40002；幂等，返回
 *       {@code {jobId, favorited: true}}；</li>
 *   <li>{@code DELETE /api/job/jobs/{jobId}/favorite}：幂等删除，返回 {@code {jobId, favorited: false}}；</li>
 *   <li>{@code GET /api/job/favorites/mine?page=&pageSize=}：本人收藏按收藏时间倒序分页。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/job")
public class JobFavoriteController {

    private final JobFavoriteService jobFavoriteService;

    public JobFavoriteController(JobFavoriteService jobFavoriteService) {
        this.jobFavoriteService = jobFavoriteService;
    }

    /**
     * 收藏职位（登录任意角色）：职位不存在 40010；职位非 PUBLISHED → 40002；幂等插入。
     */
    @PostMapping("/jobs/{jobId}/favorite")
    public Result<FavoriteResponse> favorite(@PathVariable("jobId") long jobId) {
        long uid = UserContext.requireUid();
        return Result.ok(jobFavoriteService.favorite(uid, jobId));
    }

    /**
     * 取消收藏（登录任意角色）：幂等删除，返回 favorited=false。
     */
    @DeleteMapping("/jobs/{jobId}/favorite")
    public Result<FavoriteResponse> unfavorite(@PathVariable("jobId") long jobId) {
        long uid = UserContext.requireUid();
        return Result.ok(jobFavoriteService.unfavorite(uid, jobId));
    }

    /**
     * 我的收藏分页列表：{@code ?page=&pageSize=}（page 从 1 起，pageSize 默认 10、上限 100）；
     * 含已下线职位（status 原样返回），按收藏时间倒序。
     */
    @GetMapping("/favorites/mine")
    public Result<PageResult<FavoriteJobItem>> mine(
            @RequestParam(value = "page", required = false, defaultValue = "1") int page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "10") int pageSize) {
        long uid = UserContext.requireUid();
        return Result.ok(jobFavoriteService.listMine(uid, page, pageSize));
    }
}
