package com.zhipinyuntu.talent.coach.service;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.talent.coach.CoachConstants;

import com.zhipinyuntu.talent.orgmember.seed.SeedKnowledgeCatalog;


import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

class CoachProbeRegressionTest {
    @Test
    void reviewPhrasesDistinguishIntentAndScheduling() {
        var engine = new CoachRuleEngine();
        var examples = Map.of(
                "指标完成了多少？", "R_QUANTIFIED_RESULT",
                "还有多少分钟结束？", "",
                "还有几分钟聊结果？", "",
                "项目启动前后你做了什么？", "A_PERSONAL_ACTION",
                "你怎么看这个方案？", "",
                "结果符合预期吗？", "R_QUANTIFIED_RESULT",
                "你当时为什么决定选A不选B？", "TRADEOFF",
                "指标呢？", "T_GOAL");
        examples.forEach((q,expected) -> assertThat(String.join(",",engine.matchTriggerTags(q, Map.of())))
                .as(q).isEqualTo(expected));
        assertThat(engine.matchTriggerTags("指标", Map.of())).isEmpty();
        assertThat(engine.matchTriggerTags("多少", Map.of())).isEmpty();
    }

    @SuppressWarnings("unchecked")
    @Test void sixCandidatesAndNegativeControls() throws Exception {
        var rules = new CoachRuleEngine();
        var extra = new HashMap<String,List<Pattern>>();
        for(var item : SeedKnowledgeCatalog.items()) {
            if (!item.enabled() || !"STAR_METHOD".equals(item.kbType())) continue;
            var config = item.structured();
            for (var pair : CoachConstants.TAG_TO_STAR_STAGE.entrySet()) {
                if (!pair.getValue().equals(config.get("stage"))) continue;
                for (String regex : (List<String>)config.get("triggerKeywords"))
                    extra.computeIfAbsent(pair.getKey(), k -> new ArrayList<>()).add(
                            Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
            }
        }
        var rows = new ObjectMapper().readValue(getClass().getResourceAsStream("/talent-seed/coach-candidates.json"),
                new TypeReference<List<Map<String,Object>>>(){});
        int n=0, controls=0;
        var cases=Files.readAllLines(Path.of(getClass().getResource("/coach-cases.tsv").toURI()));
        var ids=new HashSet<String>();
        for(String line : cases.subList(1,cases.size())){
            var c=line.split("\t");
            if(c.length!=4 || !ids.add(c[0]) || !Set.of("S","T","A","R","-").contains(c[2]))
                throw new IllegalArgumentException("Bad case "+c[0]);
            var person=rows.stream().filter(r->c[1].equals(r.get("code"))).findFirst().orElseThrow();
            var layers=(List<Map<String,Object>>)person.get("hiddenLayers");
            var tags=rules.matchTriggerTags(c[3],extra);
            var keys=rules.findNewlyUnlockedLayers(layers,Set.of(),tags).stream()
                    .map(m->m.get("factKey").toString()).toList();
            var actual=keys.stream().map(k->k.substring(k.lastIndexOf('_')+1)).toList();
            boolean control="-".equals(c[2]);
            if(control)controls++;
            boolean isHit=actual.contains(c[2]);
            boolean same=control?actual.isEmpty():isHit && actual.size()==1;
            n++;
            assertThat(same).as("%s 回答范围应为 %s，实际 %s", c[0], c[2], actual).isTrue();
        }
        assertThat(n).isEqualTo(30);
        assertThat(controls).isEqualTo(6);
    }

    @Test void splitIntentAndRetry() {
        var engine = new CoachRuleEngine();
        assertThat(engine.matchTriggerTags("先不聊目标，请讲讲你本人做了什么？", Map.of()))
                .containsExactly("A_PERSONAL_ACTION");
        assertThat(engine.matchTriggerTags("你本人做了什么，结果怎么样？", Map.of()))
                .containsExactly("A_PERSONAL_ACTION", "R_QUANTIFIED_RESULT");
        assertThat(engine.matchTriggerTags("没有达到目标时你做了什么？",Map.of())).contains("A_PERSONAL_ACTION");
        assertThat(engine.matchTriggerTags("先不谈进度，验收指标是什么？",Map.of()))
                .containsExactly("T_GOAL");
        assertThat(engine.matchTriggerTags("上线后的指标如何？",Map.of()))
                .containsExactly("R_QUANTIFIED_RESULT");
        assertThat(engine.matchTriggerTags("你是说系统上线了，对吧？",Map.of())).isEmpty();
    }

    @Test
    void anticipatedGainsAreNotRealisedOutcomes() {
        var engine = new CoachRuleEngine();
        for (String question : List.of("原本预期提升多少", "预计提升多少", "目标是改善多少", "预期能缩短多少时间",
                "预计上线后提升多少", "预期转化率提升多少", "上线后预计提升多少", "预计上线后转化率提升多少",
                "预计上线后 KPI 提升多少", "预计上线后会有什么效果")) {
            assertThat(engine.matchTriggerTags(question, Map.of())).as(question).containsExactly("T_GOAL");
        }
        assertThat(engine.matchTriggerTags("实际提升了多少", Map.of())).containsExactly("R_QUANTIFIED_RESULT");
        for (String q : List.of("原本预期是多少，实际提升了多少", "原本预期提升多少，最终结果怎么样",
                "原本预期提升多少而实际提升了多少", "预计提升5%，实际提升3%", "预计上线后会有什么效果，实际效果怎样", "预计上线后提升5%实际提升3%")) {
            assertThat(engine.matchTriggerTags(q, Map.of())).as(q)
                    .containsExactlyInAnyOrder("T_GOAL","R_QUANTIFIED_RESULT");
        }
    }
}
