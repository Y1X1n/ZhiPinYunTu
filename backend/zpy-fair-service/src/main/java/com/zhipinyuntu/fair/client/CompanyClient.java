package com.zhipinyuntu.fair.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Optional;

/**
 * company-service 客户端（M3_CONTRACTS §1 外部依赖调用）。
 *
 * <p>调用 {@code GET /api/company/companies/mine} 并转发当前 HR 的 {@code Authorization} 头：
 * {@code data=null} 表示 HR 尚无企业（由调用方映射 40012 或按空处理）；
 * 服务不可用 / 返回异常统一映射 60003（日志不记录 Authorization）。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class CompanyClient {

    private static final Logger log = LoggerFactory.getLogger(CompanyClient.class);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public CompanyClient(@Qualifier("companyRestClient") RestClient restClient, ObjectMapper objectMapper) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 查询当前 HR 的企业资料（转发调用者 Authorization）。
     *
     * @param authorization 当前 HR 请求的 Authorization 头（原样转发）
     * @return 企业信息；HR 尚无企业时返回 {@link Optional#empty()}
     * @throws BizException 60003：company-service 不可用或返回异常
     */
    public Optional<CompanyInfo> fetchMine(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return Optional.empty();
        }
        String raw;
        try {
            raw = restClient.get()
                    .uri("/api/company/companies/mine")
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientException ex) {
            log.error("调用 company-service 查询我的企业失败: {}", ex.getMessage());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "企业服务暂不可用，请稍后重试");
        }
        try {
            JsonNode root = objectMapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            if (root.path("code").asInt(-1) != 0) {
                log.error("company-service 查询我的企业返回业务错误: code={}", root.path("code").asInt(-1));
                throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "企业服务暂不可用，请稍后重试");
            }
            JsonNode data = root.path("data");
            if (data.isMissingNode() || data.isNull()) {
                return Optional.empty();
            }
            long id = data.path("id").asLong(0L);
            if (id <= 0L) {
                return Optional.empty();
            }
            return Optional.of(new CompanyInfo(id, textOrNull(data.get("name")), textOrNull(data.get("certStatus"))));
        } catch (JsonProcessingException ex) {
            log.error("解析 company-service 响应失败: {}", ex.getMessage());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "企业服务暂不可用，请稍后重试");
        }
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText("");
        return text.isBlank() ? null : text;
    }

    /**
     * 企业信息快照（company-service 公司对象子集）。
     *
     * @param id         企业 id
     * @param name       企业名称
     * @param certStatus 认证状态（DRAFT / REVIEWING / APPROVED / REJECTED）
     */
    public record CompanyInfo(long id, String name, String certStatus) {
    }
}
