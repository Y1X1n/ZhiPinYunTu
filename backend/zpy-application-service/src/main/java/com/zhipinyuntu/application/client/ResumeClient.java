package com.zhipinyuntu.application.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.zhipinyuntu.application.error.ApplicationErrorCode;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * resume-service 客户端（{@code GET /api/resume/resumes/{id}}，转发求职者 Authorization；超时 5s）。
 *
 * <p>M1_CONTRACTS §6 ②：不存在 → 41001，非本人 → 20003；其他失败 → 60003。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class ResumeClient {

    private static final Logger log = LoggerFactory.getLogger(ResumeClient.class);

    /** 单请求超时（resume-service 5s）。 */
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final ServiceHttpClient http;
    private final String baseUrl;

    public ResumeClient(ServiceHttpClient http,
                        @Value("${zpy.resume-service-url:http://127.0.0.1:8104}") String baseUrl) {
        this.http = http;
        this.baseUrl = baseUrl != null && baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    /**
     * 以求职者身份获取简历（转发其 Authorization 头，归属校验由 resume-service 完成）。
     *
     * @return 简历 JSON（快照）
     * @throws BizException 41001 简历不存在；20003 非本人；20001 未认证；60003 服务暂不可用
     */
    public JsonNode getResume(String resumeId, String authorization) {
        String encoded = URLEncoder.encode(resumeId, StandardCharsets.UTF_8).replace("+", "%20");
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(baseUrl + "/api/resume/resumes/" + encoded))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .GET();
        if (authorization != null && !authorization.isBlank()) {
            builder.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        UpstreamResponse response = http.send(builder.build(), "resume-service");
        if (response.isSuccess()) {
            JsonNode data = response.data();
            if (data == null || !data.isObject()) {
                throw new BizException(ApplicationErrorCode.RESUME_NOT_FOUND);
            }
            return data;
        }
        int code = response.code();
        if (code == ApplicationErrorCode.RESUME_NOT_FOUND.code()) {
            throw new BizException(ApplicationErrorCode.RESUME_NOT_FOUND);
        }
        if (code == CommonErrorCode.FORBIDDEN.code()) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (code == CommonErrorCode.UNAUTHENTICATED.code()) {
            throw new BizException(CommonErrorCode.UNAUTHENTICATED);
        }
        log.warn("resume-service 获取简历失败 status={} code={}", response.status(), code);
        throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
    }
}
