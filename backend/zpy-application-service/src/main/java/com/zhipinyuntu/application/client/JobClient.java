package com.zhipinyuntu.application.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.application.error.ApplicationErrorCode;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;

/**
 * job-service 内部接口客户端（{@code @InternalApi}，X-Internal-Token；超时 5s）。
 *
 * <ul>
 *   <li>{@code GET /api/job/internal/jobs/{id}}：职位快照（不存在 40010；其他异常 60003）；</li>
 *   <li>{@code POST /api/job/internal/jobs/{id}/apply-count}：投递数 +1（best-effort，失败忽略）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Component
public class JobClient {

    private static final Logger log = LoggerFactory.getLogger(JobClient.class);

    /** 单请求超时（job-service 5s）。 */
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final ServiceHttpClient http;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final String internalToken;

    public JobClient(ServiceHttpClient http,
                     ObjectMapper objectMapper,
                     @Value("${zpy.job-service-url:http://127.0.0.1:8103}") String baseUrl,
                     @Value("${zpy.internal-token:zpy-internal-dev-token}") String internalToken) {
        this.http = http;
        this.objectMapper = objectMapper;
        this.baseUrl = trimTrailingSlash(baseUrl);
        this.internalToken = internalToken;
    }

    /**
     * 获取职位快照（不分状态）。
     *
     * @throws BizException 40010 职位不存在；60003 服务暂不可用
     */
    public JobSnapshot getJob(long jobId) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/job/internal/jobs/" + jobId))
                .timeout(REQUEST_TIMEOUT)
                .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                .header("Accept", "application/json")
                .GET()
                .build();
        UpstreamResponse response = http.send(request, "job-service");
        if (response.isSuccess()) {
            JsonNode data = response.data();
            if (data == null || !data.isObject()) {
                throw new BizException(ApplicationErrorCode.JOB_NOT_FOUND);
            }
            JobSnapshot job;
            try {
                job = objectMapper.treeToValue(data, JobSnapshot.class);
            } catch (JsonProcessingException | IllegalArgumentException ex) {
                log.warn("解析 job-service 职位快照失败 jobId={}: {}", jobId, ex.toString());
                throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
            }
            if (job == null || job.id() == null || job.companyId() == null
                    || job.title() == null || job.title().isBlank()) {
                log.warn("job-service 职位快照缺少必要字段 jobId={}", jobId);
                throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
            }
            return job;
        }
        int code = response.code();
        if (code == ApplicationErrorCode.JOB_NOT_FOUND.code()) {
            throw new BizException(ApplicationErrorCode.JOB_NOT_FOUND);
        }
        if (code == CommonErrorCode.JOB_OFFLINE.code()) {
            throw new BizException(CommonErrorCode.JOB_OFFLINE);
        }
        log.warn("job-service 获取职位失败 jobId={} status={} code={}", jobId, response.status(), code);
        throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
    }

    /**
     * best-effort 投递数 +1（任何失败只记日志，不抛出）。
     */
    public void incrementApplyCount(long jobId) {
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(baseUrl + "/api/job/internal/jobs/" + jobId + "/apply-count"))
                    .timeout(REQUEST_TIMEOUT)
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            UpstreamResponse response = http.send(request, "job-service");
            if (!response.isSuccess()) {
                log.warn("apply-count 未成功（忽略） jobId={} status={} code={}", jobId, response.status(), response.code());
            }
        } catch (RuntimeException ex) {
            log.warn("apply-count 调用失败（忽略） jobId={}: {}", jobId, ex.toString());
        }
    }

    private static String trimTrailingSlash(String url) {
        return url != null && url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
