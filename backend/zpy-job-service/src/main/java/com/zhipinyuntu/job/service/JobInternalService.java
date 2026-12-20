package com.zhipinyuntu.job.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.job.dto.ApplyCountResponse;
import com.zhipinyuntu.job.dto.JobSnapshotResponse;
import com.zhipinyuntu.job.error.JobErrorCode;
import com.zhipinyuntu.job.repository.JobRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 服务间内部接口业务（@InternalApi，M1_CONTRACTS §4）：职位快照（不分状态）与投递计数自增。
 *
 * @author zhipinyuntu
 */
@Service
public class JobInternalService {

    private final JobRepository jobRepository;

    public JobInternalService(JobRepository jobRepository) {
        this.jobRepository = jobRepository;
    }

    /**
     * 完整职位快照（不分状态）；不存在 → 40010。
     */
    @Transactional(readOnly = true)
    public JobSnapshotResponse getSnapshot(long id) {
        return JobSnapshotResponse.from(jobRepository.findById(id)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_NOT_FOUND)));
    }

    /**
     * 投递数 +1；不存在 → 40010。
     */
    @Transactional
    public ApplyCountResponse incrementApplyCount(long id) {
        int applyCount = jobRepository.incrementApplyCount(id)
                .orElseThrow(() -> new BizException(JobErrorCode.JOB_NOT_FOUND));
        return new ApplyCountResponse(id, applyCount);
    }
}
