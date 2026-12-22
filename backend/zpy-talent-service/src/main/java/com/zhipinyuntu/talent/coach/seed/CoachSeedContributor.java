package com.zhipinyuntu.talent.coach.seed;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.talent.coach.JsonSupport;
import com.zhipinyuntu.talent.seed.TenantSeedContext;
import com.zhipinyuntu.talent.seed.TenantSeedContributor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

/**
 * COACH 种子贡献者（order=20，在 KbOrgSeedContributor 写入 kbPackageId / coachRuleConfigId 之后执行）。
 *
 * <p>幂等插入 4 个场景与 6 个虚构脱敏候选人分层剧本模板，ON CONFLICT (company_id, code) DO NOTHING。
 * 使用 context.jdbcClient() 参与外层种子事务。</p>
 */
@Component
public class CoachSeedContributor implements TenantSeedContributor {

    private static final String SCENARIOS_RESOURCE = "talent-seed/coach-scenarios.json";
    private static final String CANDIDATES_RESOURCE = "talent-seed/coach-candidates.json";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public int order() {
        return 20;
    }

    @Override
    public void seed(TenantSeedContext context) {
        Long kbPackageId = context.ids() == null ? null : context.ids().get("kbPackageId");
        Long coachRuleConfigId = context.ids() == null ? null : context.ids().get("coachRuleConfigId");
        if (kbPackageId == null || kbPackageId <= 0 || coachRuleConfigId == null || coachRuleConfigId <= 0) {
            throw new IllegalStateException(
                    "CoachSeedContributor 需要 context.ids() 中存在有效的 kbPackageId 与 coachRuleConfigId（请先执行 KB-ORG 种子）");
        }

        List<Map<String, Object>> scenarios = loadJsonList(SCENARIOS_RESOURCE);
        List<Map<String, Object>> candidates = loadJsonList(CANDIDATES_RESOURCE);

        JdbcClient jdbc = context.jdbcClient();
        long companyId = context.companyId();

        for (Map<String, Object> s : scenarios) {
            String code = JsonSupport.textOrNull(s.get("code"));
            if (code == null || code.isBlank()) {
                throw new IllegalStateException("种子场景缺少 code");
            }
            Long positionId = resolvePositionId(jdbc, companyId, JsonSupport.textOrNull(s.get("positionCode")));
            List<Map<String, Object>> checkpoints = JsonSupport.asListOfMaps(s.get("expectedCheckpoints"));
            jdbc.sql("""
                            INSERT INTO talent_svc.talent_coach_scenarios
                            (company_id, code, name, scenario_type, default_mode, job_family, position_id,
                             kb_package_id, rule_config_id, candidate_style, expected_checkpoints, max_turns, enabled)
                            VALUES (:companyId, :code, :name, :scenarioType, :defaultMode, :jobFamily, :positionId,
                                    :kbPackageId, :ruleConfigId, :candidateStyle,
                                    CAST(:expectedCheckpoints AS jsonb), :maxTurns, TRUE)
                            ON CONFLICT (company_id, code) DO NOTHING
                            """)
                    .param("companyId", companyId)
                    .param("code", code)
                    .param("name", JsonSupport.textOrDefault(s.get("name"), code))
                    .param("scenarioType", JsonSupport.textOrDefault(s.get("scenarioType"), "MIXED_FULL"))
                    .param("defaultMode", JsonSupport.textOrDefault(s.get("defaultMode"), "FREE"))
                    .param("jobFamily", JsonSupport.textOrDefault(s.get("jobFamily"), "投行"))
                    .param("positionId", positionId)
                    .param("kbPackageId", kbPackageId)
                    .param("ruleConfigId", coachRuleConfigId)
                    .param("candidateStyle", JsonSupport.textOrDefault(s.get("candidateStyle"), "CONCISE"))
                    .param("expectedCheckpoints", JsonSupport.toJson(checkpoints))
                    .param("maxTurns", s.get("maxTurns") instanceof Number n ? n.intValue() : 24)
                    .update();
        }

        for (Map<String, Object> c : candidates) {
            String code = JsonSupport.textOrNull(c.get("code"));
            if (code == null || code.isBlank()) {
                throw new IllegalStateException("种子候选人模板缺少 code");
            }
            Long positionId = resolvePositionId(jdbc, companyId, JsonSupport.textOrNull(c.get("positionCode")));
            Map<String, Object> resume = JsonSupport.asMap(c.get("resumeSnapshot"));
            List<Map<String, Object>> publicFacts = JsonSupport.asListOfMaps(c.get("publicFacts"));
            List<Map<String, Object>> hiddenLayers = JsonSupport.asListOfMaps(c.get("hiddenLayers"));
            List<Map<String, Object>> concerns = JsonSupport.asListOfMaps(c.get("attractionConcerns"));
            jdbc.sql("""
                            INSERT INTO talent_svc.talent_coach_candidates
                            (company_id, code, label, job_family, position_id, resume_snapshot, public_facts,
                             hidden_layers, attraction_concerns, kb_package_id, created_by)
                            VALUES (:companyId, :code, :label, :jobFamily, :positionId,
                                    CAST(:resumeSnapshot AS jsonb), CAST(:publicFacts AS jsonb),
                                    CAST(:hiddenLayers AS jsonb), CAST(:attractionConcerns AS jsonb),
                                    :kbPackageId, :createdBy)
                            ON CONFLICT (company_id, code) DO NOTHING
                            """)
                    .param("companyId", companyId)
                    .param("code", code)
                    .param("label", JsonSupport.textOrDefault(c.get("label"), code))
                    .param("jobFamily", JsonSupport.textOrDefault(c.get("jobFamily"), "投行"))
                    .param("positionId", positionId)
                    .param("resumeSnapshot", JsonSupport.toJson(resume))
                    .param("publicFacts", JsonSupport.toJson(publicFacts))
                    .param("hiddenLayers", JsonSupport.toJson(hiddenLayers))
                    .param("attractionConcerns", JsonSupport.toJson(concerns))
                    .param("kbPackageId", kbPackageId)
                    .param("createdBy", context.operatorUserId())
                    .update();
        }
    }

    private Long resolvePositionId(JdbcClient jdbc, long companyId, String positionCode) {
        if (positionCode == null || positionCode.isBlank()) {
            return null;
        }
        return jdbc.sql("SELECT id FROM talent_svc.talent_positions WHERE company_id = :companyId AND position_code = :code")
                .param("companyId", companyId)
                .param("code", positionCode)
                .query(Long.class)
                .optional()
                .orElse(null);
    }

    private List<Map<String, Object>> loadJsonList(String classpathLocation) {
        ClassPathResource resource = new ClassPathResource(classpathLocation);
        try (InputStream in = resource.getInputStream()) {
            List<Map<String, Object>> list = MAPPER.readValue(in, new TypeReference<List<Map<String, Object>>>() {
            });
            if (list == null || list.isEmpty()) {
                throw new IllegalStateException("种子 JSON 内容为空: " + classpathLocation);
            }
            return list;
        } catch (Exception ex) {
            throw new IllegalStateException("读取 COACH 种子 JSON 失败: " + classpathLocation, ex);
        }
    }
}
