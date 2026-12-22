package com.zhipinyuntu.talent.coach.seed;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.talent.coach.CoachConstants;
import com.zhipinyuntu.talent.seed.TenantSeedContext;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CoachSeedContributorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void orderIs20AfterKbOrg() {
        assertThat(new CoachSeedContributor().order()).isEqualTo(20);
    }

    @Test
    void missingKbPackageOrRuleConfigId_throwsIllegalState() {
        CoachSeedContributor contributor = new CoachSeedContributor();
        TenantSeedContext ctx1 = new TenantSeedContext(1L, 10L, mock(JdbcClient.class), new HashMap<>(Map.of("kbPackageId", 5L)));
        assertThatThrownBy(() -> contributor.seed(ctx1)).isInstanceOf(IllegalStateException.class);

        TenantSeedContext ctx2 = new TenantSeedContext(1L, 10L, mock(JdbcClient.class),
                new HashMap<>(Map.of("coachRuleConfigId", 7L)));
        assertThatThrownBy(() -> contributor.seed(ctx2)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void seed_writes4ScenariosAnd6CandidatesIdempotentlyWithLockedIds() throws Exception {
        JdbcClient jdbc = mock(JdbcClient.class);
        JdbcClient.StatementSpec spec = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<Long> querySpec = mock(JdbcClient.MappedQuerySpec.class);

        when(jdbc.sql(anyString())).thenReturn(spec);
        when(spec.param(anyString(), any())).thenReturn(spec);
        when(spec.update()).thenReturn(1);
        when(spec.query(any(Class.class))).thenReturn(querySpec);
        when(querySpec.optional()).thenReturn(Optional.of(88L));

        TenantSeedContext ctx = new TenantSeedContext(9L, 77L, jdbc,
                new HashMap<>(Map.of("kbPackageId", 123L, "coachRuleConfigId", 456L)));

        CoachSeedContributor contributor = new CoachSeedContributor();
        contributor.seed(ctx);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).sql(sqlCaptor.capture());
        List<String> inserts = sqlCaptor.getAllValues().stream()
                .filter(s -> s.contains("INSERT INTO talent_svc.talent_coach_"))
                .toList();

        assertThat(inserts).hasSize(10);
        assertThat(inserts.stream().filter(s -> s.contains("talent_coach_scenarios"))).hasSize(4);
        assertThat(inserts.stream().filter(s -> s.contains("talent_coach_candidates"))).hasSize(6);
        for (String sql : inserts) {
            assertThat(sql).contains("ON CONFLICT (company_id, code) DO NOTHING");
            assertThat(sql).contains("CAST(").contains("AS jsonb)");
        }

        // 校验 kbPackageId 与 ruleConfigId 参数绑定正确
        ArgumentCaptor<String> paramNameCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object> paramValCaptor = ArgumentCaptor.forClass(Object.class);
        verify(spec, atLeastOnce()).param(paramNameCaptor.capture(), paramValCaptor.capture());
        List<String> names = paramNameCaptor.getAllValues();
        List<Object> values = paramValCaptor.getAllValues();
        List<Long> kbIds = new ArrayList<>();
        List<Long> ruleIds = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            if ("kbPackageId".equals(names.get(i))) {
                kbIds.add(((Number) values.get(i)).longValue());
            }
            if ("ruleConfigId".equals(names.get(i))) {
                ruleIds.add(((Number) values.get(i)).longValue());
            }
        }
        assertThat(kbIds).containsOnly(123L);
        assertThat(ruleIds).containsOnly(456L);

        // 重复执行不报错（ON CONFLICT 幂等），验证可重复调用
        contributor.seed(ctx);
        verify(spec, times(20)).update();
    }

    @Test
    void seedJsons_structureDimensionsTriggersAndPublicSpoilerBoundary() throws Exception {
        List<Map<String, Object>> scenarios = readList("talent-seed/coach-scenarios.json");
        List<Map<String, Object>> candidates = readList("talent-seed/coach-candidates.json");

        assertThat(scenarios).extracting(s -> s.get("code")).containsExactly(
                "SC_STAR_IB", "SC_PRO_RS", "SC_ATTRACTION_WM", "SC_FULL_MIXED");
        for (Map<String, Object> s : scenarios) {
            List<Map<String, Object>> cps = castList(s.get("expectedCheckpoints"));
            assertThat(cps.size()).isBetween(6, 10);
            Set<String> dims = new java.util.HashSet<>();
            for (Map<String, Object> cp : cps) {
                assertThat(CoachConstants.DIMENSION_CODES).contains(String.valueOf(cp.get("dimensionCode")));
                assertThat(cp).containsKeys("checkpointCode", "dimensionCode", "label", "isRequired", "itemCode");
                dims.add(String.valueOf(cp.get("dimensionCode")));
            }
            assertThat(dims).containsExactlyInAnyOrderElementsOf(CoachConstants.DIMENSION_CODES);
        }

        assertThat(candidates).hasSize(6);
        assertThat(candidates.get(0).get("code")).isEqualTo("CAND_IB_01");
        assertThat(candidates.stream().anyMatch(c -> "CAND_FT_01".equals(c.get("code")))).isTrue();

        Pattern quantifiedNumber = Pattern.compile("\\d+(?:\\.\\d+)?%");
        for (Map<String, Object> c : candidates) {
            Map<String, Object> resume = (Map<String, Object>) c.get("resumeSnapshot");
            List<Map<String, Object>> publicFacts = castList(c.get("publicFacts"));
            List<Map<String, Object>> layers = castList(c.get("hiddenLayers"));
            List<Map<String, Object>> concerns = castList(c.get("attractionConcerns"));

            assertThat(publicFacts.size()).isBetween(3, 5);
            assertThat(concerns.size()).isBetween(1, 2);
            assertThat(layers).hasSize(4);

            List<String> expectedTags = List.of("S_BACKGROUND", "T_GOAL", "A_PERSONAL_ACTION", "R_QUANTIFIED_RESULT");
            for (int i = 0; i < 4; i++) {
                assertThat(castStrings(layers.get(i).get("triggerTags"))).containsExactly(expectedTags.get(i));
                assertThat(layers.get(i).get("factKey")).asString().isNotBlank();
                assertThat(layers.get(i).get("layerText")).asString().isNotBlank();
            }

            String aText = String.valueOf(layers.get(2).get("layerText"));
            String rText = String.valueOf(layers.get(3).get("layerText"));
            // A、R 层含明确量化数字
            assertThat(Pattern.compile("\\d").matcher(aText).find()).isTrue();
            assertThat(Pattern.compile("\\d").matcher(rText).find()).isTrue();
            // R 层含明确百分数量化数字
            assertThat(quantifiedNumber.matcher(rText).find()).isTrue();

            // 公开 resume 与 publicFacts 不含隐藏层的百分数量化数字、隐藏唯一大数字 token
            String publicJson = MAPPER.writeValueAsString(Map.of("resume", resume, "facts", publicFacts));
            assertThat(resume.toString()).doesNotContain("hiddenLayers", "layerText");
            for (int i = 2; i < 4; i++) {
                String hiddenText = String.valueOf(layers.get(i).get("layerText"));
                java.util.regex.Matcher m = quantifiedNumber.matcher(hiddenText);
                while (m.find()) {
                    String pctToken = m.group();
                    assertThat(publicJson).as("公开层不应泄露隐藏量化数字 " + pctToken + "，候选人 " + c.get("code"))
                            .doesNotContain(pctToken);
                }
            }
        }
        // 契约 PRD 示例关键量化数字确实存在于剧本
        String allHidden = candidates.stream()
                .flatMap(c -> castList(c.get("hiddenLayers")).stream())
                .map(l -> String.valueOf(l.get("layerText")))
                .reduce("", (a, b) -> a + "\n" + b);
        assertThat(allHidden).contains("4.6%", "42").contains("提前 3 天").contains("1200");
    }

    private List<Map<String, Object>> readList(String location) throws Exception {
        try (InputStream in = new ClassPathResource(location).getInputStream()) {
            return MAPPER.readValue(in, new TypeReference<List<Map<String, Object>>>() {
            });
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> castList(Object o) {
        return (List<Map<String, Object>>) o;
    }

    @SuppressWarnings("unchecked")
    private List<String> castStrings(Object o) {
        return (List<String>) o;
    }
}
