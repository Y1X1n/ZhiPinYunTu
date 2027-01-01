package com.zhipinyuntu.job.client;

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
 * <p>{@link #fetchCompanyStatus(long)} 调用内部接口 {@code GET /api/company/internal/companies/{id}}
 * （{@code @InternalApi}，请求头 {@code X-Internal-Token}）按企业 id 反查状态，供管理端审核通过等
 * 没有企业 Authorization 的场景校验冻结（M6_CONTRACTS §3）；企业不存在（业务码 30003）返回
 * {@link Optional#empty()}，连接 / 其它业务错误同样映射 60003。日志不打印内部 Token。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class CompanyClient {

    private static final Logger log = LoggerFactory.getLogger(CompanyClient.class);

    /** company-service「企业资料不存在」业务码（CompanyErrorCode.COMPANY_NOT_FOUND，按 id 反查时映射为空）。 */
    static final int COMPANY_NOT_FOUND_CODE = 30003;
    /** 内部按 id 查询企业状态路径（company-service InternalCompanyController）。 */
    static final String COMPANY_STATUS_PATH = "/api/company/internal/companies/{id}";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String internalToken;

    public CompanyClient(@Qualifier("companyRestClient") RestClient restClient, ObjectMapper objectMapper,
                         @Value("${zpy.internal-token:zpy-internal-dev-token}") String internalToken) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
        this.internalToken = internalToken == null ? "" : internalToken;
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
            return Optional.of(parseCompanyInfo(data));
        } catch (JsonProcessingException ex) {
            log.error("解析 company-service 响应失败: {}", ex.getMessage());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "企业服务暂不可用，请稍后重试");
        }
    }

    /**
     * 按企业 id 查询状态（内部接口 {@code GET /api/company/internal/companies/{id}}，带 {@code X-Internal-Token}）。
     *
     * <p>供管理端审核通过等没有企业 Authorization 头的场景校验冻结（M6_CONTRACTS §3）；
     * 任意认证状态均如实返回（不做 APPROVED 过滤），由调用方按 {@code frozen} / {@code certStatus} 自行判断。</p>
     *
     * @param companyId 企业 id（取自职位 {@code company_id}，非用户输入）
     * @return 企业信息（name / industry 可能为 null）；企业不存在（业务码 30003 / {@code data=null}）返回 {@link Optional#empty()}
     * @throws BizException 60003：company-service 不可用、返回异常或其它业务错误
     */
    public Optional<CompanyInfo> fetchCompanyStatus(long companyId) {
        String raw;
        try {
            raw = restClient.get()
                    .uri(COMPANY_STATUS_PATH, companyId)
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientException ex) {
            log.error("调用 company-service 查询企业状态失败 companyId={}: {}", companyId, ex.getMessage());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "企业服务暂不可用，请稍后重试");
        }
        try {
            JsonNode root = objectMapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            int code = root.path("code").asInt(-1);
            if (code != 0) {
                if (code == COMPANY_NOT_FOUND_CODE) {
                    log.info("company-service 按 id 查询企业不存在 companyId={}", companyId);
                    return Optional.empty();
                }
                log.error("company-service 查询企业状态返回业务错误 companyId={} code={}", companyId, code);
                throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "企业服务暂不可用，请稍后重试");
            }
            JsonNode data = root.path("data");
            if (data.isMissingNode() || data.isNull()) {
                return Optional.empty();
            }
            return Optional.of(parseCompanyInfo(data));
        } catch (JsonProcessingException ex) {
            log.error("解析 company-service 响应失败 companyId={}: {}", companyId, ex.getMessage());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "企业服务暂不可用，请稍后重试");
        }
    }

    private static CompanyInfo parseCompanyInfo(JsonNode data) {
        return new CompanyInfo(
                data.path("id").asLong(0L),
                textOrNull(data.get("name")),
                textOrNull(data.get("industry")),
                textOrNull(data.get("certStatus")),
                data.path("frozen").asBoolean(false));
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText("");
        return text.isBlank() ? null : text;
    }

    /**
     * 企业信息快照（company-service 公司对象子集；{@link #fetchMine} 与 {@link #fetchCompanyStatus(long)} 共用，
     * 后者 name / industry 可能为 null）。
     *
     * @param id         企业 id
     * @param name       企业名称
     * @param industry   所属行业（AI 生成行业上下文）
     * @param certStatus 认证状态（DRAFT / REVIEWING / APPROVED / REJECTED）
     * @param frozen     是否已冻结（M6_CONTRACTS §3：APPROVED 且冻结时不可提交发布职位 / 恢复招聘 / 审核通过 → 30013）
     */
    public record CompanyInfo(long id, String name, String industry, String certStatus, boolean frozen) {
    }
}
