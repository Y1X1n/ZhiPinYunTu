package com.zhipinyuntu.fair.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Optional;

/**
 * job-service 内部接口客户端（M3_CONTRACTS §1 外部依赖调用）。
 *
 * <p>调用 {@code GET /api/job/internal/jobs/{jobId}}（{@code @InternalApi}，X-Internal-Token）取职位快照：
 * 职位不存在（job-service 40010）返回 {@link Optional#empty()}；服务不可用 / 返回异常映射 60003。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class JobClient {

    private static final Logger log = LoggerFactory.getLogger(JobClient.class);

    /** job-service 职位不存在错误码（JobErrorCode.JOB_NOT_FOUND）。 */
    static final int JOB_NOT_FOUND_CODE = 40010;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String internalToken;

    public JobClient(@Qualifier("jobRestClient") RestClient restClient, ObjectMapper objectMapper,
                     @Value("${zpy.internal-token:${INTERNAL_TOKEN:zpy-internal-dev-token}}") String internalToken) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
        this.internalToken = internalToken;
    }

    /**
     * 获取职位完整快照（不分状态）。
     *
     * @param jobId 职位 id
     * @return 职位快照；职位不存在时返回 {@link Optional#empty()}
     * @throws BizException 60003：job-service 不可用或响应异常
     */
    public Optional<JobSnapshot> fetchSnapshot(long jobId) {
        String raw;
        try {
            raw = restClient.get()
                    .uri("/api/job/internal/jobs/{id}", jobId)
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientException ex) {
            log.warn("调用 job-service 获取职位快照失败 jobId={}: {}", jobId, ex.getMessage());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "职位服务暂不可用，请稍后重试");
        }
        try {
            JsonNode root = objectMapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            int code = root.path("code").asInt(-1);
            if (code == JOB_NOT_FOUND_CODE) {
                return Optional.empty();
            }
            if (code != 0) {
                log.warn("job-service 获取职位快照返回业务错误 jobId={} code={}", jobId, code);
                throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "职位服务暂不可用，请稍后重试");
            }
            JsonNode data = root.path("data");
            if (!data.isObject()) {
                return Optional.empty();
            }
            JobSnapshot snapshot = objectMapper.treeToValue(data, JobSnapshot.class);
            if (snapshot == null || snapshot.id() == null) {
                return Optional.empty();
            }
            return Optional.of(snapshot);
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            log.warn("解析 job-service 职位快照失败 jobId={}: {}", jobId, ex.toString());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "职位服务暂不可用，请稍后重试");
        }
    }

    /**
     * 职位内部快照（job-service JobSnapshotResponse 子集；M3_CONTRACTS §1）。
     *
     * @param id                职位 id
     * @param hrUserId          发布 HR 用户 id
     * @param companyId         企业 id
     * @param companyName       企业名称
     * @param title             职位名称
     * @param status            职位状态（DRAFT / REVIEWING / PUBLISHED / REJECTED / PAUSED / OFFLINE）
     * @param city              城市
     * @param category          职位类别
     * @param workType          工作类型
     * @param salaryMin         薪资下限
     * @param salaryMax         薪资上限
     * @param salaryNegotiable  是否面议
     * @param experience        经验要求
     * @param education         学历要求
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record JobSnapshot(
            Long id,
            Long hrUserId,
            Long companyId,
            String companyName,
            String title,
            String status,
            String city,
            String category,
            String workType,
            Integer salaryMin,
            Integer salaryMax,
            Boolean salaryNegotiable,
            String experience,
            String education) {
    }
}
