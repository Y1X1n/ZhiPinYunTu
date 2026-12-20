package com.zhipinyuntu.job.client;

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
 * company-service 客户端（M1_CONTRACTS §4 公司校验；M5_CONTRACTS §1.3 企业归属）。
 *
 * <p>调用 {@code GET /api/company/companies/mine} 并转发当前 HR 的 {@code Authorization} 头：
 * {@code data=null} 表示 HR 既非企业 owner 也非任何企业成员（由调用方按场景映射 40012 / 空分页 / 20003）；
 * 服务不可用 / 返回异常映射 60003。M5 起 owner 与企业成员均返回其所属企业（含 {@code myRole}）。</p>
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
     * 查询当前 HR 的企业资料。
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
                log.error("company-service 查询我的企业返回业务错误: {}", raw);
                throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "企业服务暂不可用，请稍后重试");
            }
            JsonNode data = root.path("data");
            if (data.isMissingNode() || data.isNull()) {
                return Optional.empty();
            }
            return Optional.of(new CompanyInfo(
                    data.path("id").asLong(0L),
                    textOrNull(data.get("name")),
                    textOrNull(data.get("industry")),
                    textOrNull(data.get("certStatus")),
                    data.path("frozen").asBoolean(false)));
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
     * @param industry   所属行业（AI 生成行业上下文）
     * @param certStatus 认证状态（DRAFT / REVIEWING / APPROVED / REJECTED）
     * @param frozen     是否已冻结（M6_CONTRACTS §3：APPROVED 且冻结时不可提交发布职位 → 30013）
     */
    public record CompanyInfo(long id, String name, String industry, String certStatus, boolean frozen) {
    }
}
