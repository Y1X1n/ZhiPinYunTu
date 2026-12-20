package com.zhipinyuntu.job.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobStatus;
import com.zhipinyuntu.job.dto.FavoriteJobItem;
import com.zhipinyuntu.job.dto.FavoriteResponse;
import com.zhipinyuntu.job.error.JobErrorCode;
import com.zhipinyuntu.job.repository.FavoriteRepository;
import com.zhipinyuntu.job.repository.JobRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 收藏职位业务（M4_CONTRACTS §1，JS-JOB-07）。
 *
 * <ul>
 *   <li>收藏：职位不存在 40010；职位非 PUBLISHED（已下线 / 已暂停 / 草稿等）→ 40002；
 *       {@code INSERT ... ON CONFLICT (user_id, job_id) DO NOTHING} 幂等，已收藏直接成功；</li>
 *   <li>取消收藏：幂等删除（未收藏 / 职位不存在均直接成功）；</li>
 *   <li>我的收藏：JOIN 职位当前数据，按收藏时间倒序分页（含已下线职位，status 原样返回；
 *       total 为收藏总数，pageSize 上限 100）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class JobFavoriteService {

    private final FavoriteRepository favoriteRepository;
    private final JobRepository jobRepository;

    public JobFavoriteService(FavoriteRepository favoriteRepository, JobRepository jobRepository) {
        this.favoriteRepository = favoriteRepository;
        this.jobRepository = jobRepository;
    }

    /**
     * 收藏职位：职位不存在 40010；职位非 PUBLISHED → 40002；幂等插入，重复收藏仍返回 favorited=true。
     */
    @Transactional
    public FavoriteResponse favorite(long uid, long jobId) {
        Job job = jobRepository.findById(jobId)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_NOT_FOUND));
        if (job.status() != JobStatus.PUBLISHED) {
            throw new BizException(CommonErrorCode.JOB_OFFLINE);
        }
        favoriteRepository.insertIgnore(uid, jobId);
        return new FavoriteResponse(jobId, true);
    }

    /**
     * 取消收藏：幂等删除，未收藏或职位不存在均直接成功并返回 favorited=false。
     */
    @Transactional
    public FavoriteResponse unfavorite(long uid, long jobId) {
        favoriteRepository.delete(uid, jobId);
        return new FavoriteResponse(jobId, false);
    }

    /**
     * 我的收藏分页列表：按收藏时间倒序；page 从 1 起，pageSize 默认 10、上限 100；total 为收藏总数。
     */
    @Transactional(readOnly = true)
    public PageResult<FavoriteJobItem> listMine(long uid, int pageParam, int pageSizeParam) {
        int page = PageResult.clampPage(pageParam);
        int pageSize = PageResult.clampPageSize(pageSizeParam, 10);
        long total = favoriteRepository.countByUser(uid);
        List<FavoriteJobItem> items = total == 0
                ? List.of()
                : favoriteRepository.listByUser(uid, pageSize, (long) (page - 1) * pageSize);
        return PageResult.of(total, page, pageSize, items);
    }
}
