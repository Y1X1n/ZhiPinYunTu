package com.zhipinyuntu.application.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;

/**
 * company-service 客户端（{@code GET /api/company/companies/mine}，转发 HR 的 Authorization；超时 5s）。
 *
 * <p>M1_CONTRACTS §6：HR 归属校验——取 HR 自己的公司 id 与投递记录的 companyId 比对；
 * 无公司返回 {@code null}（调用方按越权或空列表处理）。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class CompanyClient {

    private static final Logger log = LoggerFactory.getLogger(CompanyClient.class);

    /** 单请求超时（company-service 5s）。 */
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final ServiceHttpClient http;
    private final String baseUrl;

    public CompanyClient(ServiceHttpClient http,
                         @Value("${zpy.company-service-url:http://127.0.0.1:8102}") String baseUrl) {
        this.http = http;
        this.baseUrl = baseUrl != null && baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    /**
     * 查询 HR 自己的公司 id；HR 尚未创建公司返回 {@code null}。
     *
     * @throws BizException 20003 无权限（非 HR / Token 角色不符）；20001 未认证；60003 服务暂不可用
     */
    public Long getCompanyId(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/company/companies/mine"))
                .timeout(REQUEST_TIMEOUT)
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .header("Accept", "application/json")
                .GET()
                .build();
        UpstreamResponse response = http.send(request, "company-service");
        if (response.isSuccess()) {
            JsonNode data = response.data();
            if (data == null || !data.isObject()) {
                return null;
            }
            JsonNode id = data.get("id");
            if (id == null || !id.canConvertToLong() || id.asLong() <= 0) {
                return null;
            }
            return id.asLong();
        }
        int code = response.code();
        if (code == CommonErrorCode.FORBIDDEN.code()) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (code == CommonErrorCode.UNAUTHENTICATED.code()) {
            throw new BizException(CommonErrorCode.UNAUTHENTICATED);
        }
        log.warn("company-service 查询我的公司失败 status={} code={}", response.status(), code);
        throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
    }
}
