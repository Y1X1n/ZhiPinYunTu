package com.zhipinyuntu.resume.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.resume.error.ResumeErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * job-service 内部接口客户端（M5_CONTRACTS §2 推荐候选人取职位快照）。
 *
 * <p>调用 {@code GET /api/job/internal/jobs/{jobId}}（{@code @InternalApi}，请求头 {@code X-Internal-Token}；
 * 连接超时 2s、单请求超时 5s），解析统一 {@code Result} 信封 {@code {code, message, data}}：</p>
 * <ul>
 *   <li>成功（HTTP 2xx 且 {@code code == 0} 且 data 为对象）→ {@link JobSnapshot}；</li>
 *   <li>职位不存在 / 非 2xx / 非 JSON / 结构不合法 / 网络失败 / 超时 → 透传既有码 40010
 *       ({@link ResumeErrorCode#JOB_NOT_FOUND})；</li>
 *   <li>上游信封显式返回 40002 → {@link ResumeErrorCode#JOB_OFFLINE}。</li>
 * </ul>
 *
 * <p>日志只记录 jobId 与状态 / 异常摘要，不记录内部 Token。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class JobClient {

    private static final Logger log = LoggerFactory.getLogger(JobClient.class);

    /** 连接超时。 */
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    /** 单请求超时（含读取）。 */
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final String internalToken;

    public JobClient(ObjectMapper objectMapper,
                     @Value("${zpy.job-service-url:http://127.0.0.1:8103}") String baseUrl,
                     @Value("${zpy.internal-token:zpy-internal-dev-token}") String internalToken) {
        this.objectMapper = objectMapper;
        this.baseUrl = trimTrailingSlash(baseUrl);
        this.internalToken = internalToken;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    /**
     * 获取职位快照（不分状态，由调用方校验 status）。
     *
     * @param jobId 职位 id
     * @return 职位快照（非 null）
     * @throws BizException 40010 职位不存在 / 调用失败；40002 上游显式下线码
     */
    public JobSnapshot getJob(long jobId) {
        HttpResponse<String> response;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/job/internal/jobs/" + jobId))
                    .timeout(REQUEST_TIMEOUT)
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("调用 job-service 被中断 jobId={}", jobId);
            throw new BizException(ResumeErrorCode.JOB_NOT_FOUND);
        } catch (Exception ex) {
            log.warn("调用 job-service 失败 jobId={}: {}", jobId, ex.toString());
            throw new BizException(ResumeErrorCode.JOB_NOT_FOUND);
        }

        JsonNode body = parseJson(response.body());
        int code = envelopeCode(body);
        if (response.statusCode() >= 200 && response.statusCode() < 300 && code == 0) {
            JsonNode data = body == null ? null : body.get("data");
            if (data == null || !data.isObject()) {
                log.warn("job-service 职位快照缺失 data jobId={}", jobId);
                throw new BizException(ResumeErrorCode.JOB_NOT_FOUND);
            }
            try {
                JobSnapshot snapshot = objectMapper.treeToValue(data, JobSnapshot.class);
                if (snapshot == null) {
                    throw new BizException(ResumeErrorCode.JOB_NOT_FOUND);
                }
                return snapshot;
            } catch (JsonProcessingException | IllegalArgumentException ex) {
                log.warn("解析 job-service 职位快照失败 jobId={}: {}", jobId, ex.toString());
                throw new BizException(ResumeErrorCode.JOB_NOT_FOUND);
            }
        }
        if (code == ResumeErrorCode.JOB_OFFLINE.code()) {
            throw new BizException(ResumeErrorCode.JOB_OFFLINE);
        }
        log.warn("job-service 获取职位未成功 jobId={} httpStatus={} code={}", jobId, response.statusCode(), code);
        throw new BizException(ResumeErrorCode.JOB_NOT_FOUND);
    }

    private JsonNode parseJson(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(text);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private static int envelopeCode(JsonNode body) {
        if (body != null && body.isObject() && body.has("code") && body.get("code").canConvertToInt()) {
            return body.get("code").asInt();
        }
        return -1;
    }

    private static String trimTrailingSlash(String url) {
        return url != null && url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
