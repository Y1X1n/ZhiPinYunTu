package com.zhipinyuntu.job.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.job.error.JobErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Optional;

/**
 * AI 服务客户端（M1_CONTRACTS §4 / §8）。
 *
 * <ul>
 *   <li>{@code POST /api/ai/job/generate}（AI-JOB-01）：JD + 岗位画像生成；失败 / 返回结构不完整 → 40013；</li>
 *   <li>{@code POST /api/ai/compliance/check}（AI-CRC-01）：内容合规检查；失败返回 {@link Optional#empty()}
 *       由提交发布逻辑降级为人工审核（riskLevel=null，待管理端人工判定）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Component
public class AiClient {

    private static final Logger log = LoggerFactory.getLogger(AiClient.class);

    private final RestClient generateClient;
    private final RestClient complianceClient;
    private final ObjectMapper objectMapper;

    public AiClient(@Qualifier("aiGenerateRestClient") RestClient generateClient,
                    @Qualifier("aiComplianceRestClient") RestClient complianceClient,
                    ObjectMapper objectMapper) {
        this.generateClient = generateClient;
        this.complianceClient = complianceClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 调用 AI 生成职位描述与岗位画像（AI-JOB-01）。
     *
     * @throws BizException 40013：AI 调用失败 / 超时 / 返回结构不完整
     */
    public JobGenerateResult generate(GeneratePrompt prompt) {
        try {
            String raw = generateClient.post()
                    .uri("/api/ai/job/generate")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(prompt)
                    .retrieve()
                    .body(String.class);
            JsonNode node = objectMapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            String description = node.path("description").asText("");
            JsonNode profile = node.get("profile");
            if (description.isBlank() || profile == null || !profile.isObject()
                    || !profile.path("skills").isArray()) {
                log.error("AI 职位生成返回结构不完整: {}", raw);
                throw new BizException(JobErrorCode.AI_GENERATE_FAILED);
            }
            return new JobGenerateResult(description, profile);
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("调用 AI 职位生成失败: {}", ex.toString());
            throw new BizException(JobErrorCode.AI_GENERATE_FAILED);
        }
    }

    /**
     * 调用 AI 内容合规检查（AI-CRC-01）。
     *
     * @return 合规检查结果；AI 不可用 / 超时 / 返回不合法时返回 {@link Optional#empty()}（调用方降级人工审核）
     */
    public Optional<ComplianceResult> checkCompliance(String title, String description, String companyName) {
        try {
            String raw = complianceClient.post()
                    .uri("/api/ai/compliance/check")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(new CompliancePrompt(title, description, companyName))
                    .retrieve()
                    .body(String.class);
            JsonNode node = objectMapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            String riskLevel = node.path("riskLevel").asText("").trim();
            if (riskLevel.isEmpty()) {
                log.warn("AI 合规检查返回缺少 riskLevel，降级人工审核: {}", raw);
                return Optional.empty();
            }
            JsonNode hitItems = node.get("hitItems");
            if (hitItems == null || !hitItems.isArray()) {
                hitItems = objectMapper.createArrayNode();
            }
            String summary = node.hasNonNull("summary") ? node.get("summary").asText() : null;
            return Optional.of(new ComplianceResult(riskLevel, hitItems, summary));
        } catch (Exception ex) {
            log.warn("调用 AI 合规检查失败，降级人工审核: {}", ex.toString());
            return Optional.empty();
        }
    }

    /**
     * AI-JOB-01 请求体（M1_CONTRACTS §8）。
     */
    public record GeneratePrompt(
            String title,
            String category,
            String city,
            String workType,
            Integer salaryMin,
            Integer salaryMax,
            String experience,
            String education,
            Integer headcount,
            String companyName,
            String companyIndustry) {
    }

    /**
     * AI-CRC-01 请求体（M1_CONTRACTS §8）。
     */
    public record CompliancePrompt(String title, String description, String companyName) {
    }

    /**
     * AI-JOB-01 结果：JD 正文 + 岗位画像 JSON。
     */
    public record JobGenerateResult(String description, JsonNode profile) {
    }

    /**
     * AI-CRC-01 结果：风险等级 + 命中项 + 摘要。
     */
    public record ComplianceResult(String riskLevel, JsonNode hitItems, String summary) {
    }
}
