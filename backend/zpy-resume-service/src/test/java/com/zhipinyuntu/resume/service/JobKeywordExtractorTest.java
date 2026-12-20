package com.zhipinyuntu.resume.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 岗位关键词提取单测（M5_CONTRACTS §2）：profile.skills 安全解析（JsonNode / Map / JSON 串 / 非法值）、
 * 英文按非字母数字切分并去停用词与单字符、中文停用短语剥离与整段 / 2-gram 切分、去重保序、上限 30。
 */
class JobKeywordExtractorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static List<String> extract(Object profile, String title, String category) {
        return JobKeywordExtractor.extract(profile, title, category);
    }

    private static Object json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void extractsFromProfileSkillsTitleAndCategory_dedupedInOrder() {
        Object profile = json("{\"skills\":[\"Java\",\"Spring Boot\"],\"dimensions\":[],\"summary\":\"x\"}");

        List<String> keywords = extract(profile, "Java后端开发工程师", "后端开发");

        assertThat(keywords).containsExactly("Java", "Spring Boot", "Spring", "Boot", "后端");
        assertThat(keywords).hasSizeLessThanOrEqualTo(JobKeywordExtractor.MAX_KEYWORDS);
    }

    @Test
    void chineseTitle_frontendAndBackend_keptAsWholeShortSegment() {
        assertThat(extract(null, "前端开发工程师", null)).containsExactly("前端");
        assertThat(extract(null, "资深后端开发工程师", null)).containsExactly("后端");
        assertThat(extract(null, "测试工程师", null)).containsExactly("测试");
        assertThat(extract(null, "产品经理", "产品经理")).containsExactly("产品经理");
        assertThat(extract(null, "大数据开发工程师", null)).containsExactly("大数据");
    }

    @Test
    void chineseTitle_withEmbeddedEnglish_matchesJava() {
        assertThat(extract(null, "高级Java后端开发工程师", "Java开发")).containsExactly("Java", "后端");
    }

    @Test
    void dropsEnglishStopWordsShortTokensAndPureDigits() {
        List<String> keywords = extract(null, "The A Java and Go of to in Developer 35 3D 2024", null);

        assertThat(keywords).containsExactly("Java", "Go", "Developer", "3D");
    }

    @Test
    void dedupesCaseInsensitively_keepingFirstOriginalCase() {
        assertThat(extract(null, "JAVA java Java 后端 后端", null)).containsExactly("JAVA", "后端");
    }

    @Test
    void profileAcceptsMapJsonStringAndCommaText_andToleratesInvalidShapes() {
        assertThat(extract(Map.of("skills", List.of("Python", "Django")), null, null))
                .containsExactly("Python", "Django");
        assertThat(extract("{\"skills\":[\"Go\",\"Kubernetes\"]}", null, null))
                .containsExactly("Go", "Kubernetes");
        assertThat(extract(json("{\"skills\":\"Java, MySQL\"}"), null, null))
                .containsExactly("Java", "MySQL");
        assertThat(extract(json("{\"skills\":[{\"name\":\"Redis\"}]}"), null, null))
                .containsExactly("Redis");

        assertThat(extract(null, "Kotlin", null)).containsExactly("Kotlin");
        assertThat(extract("not json", "Kotlin", null)).containsExactly("Kotlin");
        assertThat(extract(Map.of(), "Kotlin", null)).containsExactly("Kotlin");
        assertThat(extract(json("{\"skills\":null}"), "Kotlin", null)).containsExactly("Kotlin");
        assertThat(extract(json("{\"skills\":123}"), "Kotlin", null)).containsExactly("Kotlin");
        assertThat(extract(json("[]"), "Kotlin", null)).containsExactly("Kotlin");
    }

    @Test
    void punctuatedSkills_keepWholeSkillFormPlusTokens() {
        List<String> keywords = extract(
                Map.of("skills", List.of("C++", "Node.js", "Vue.js")), null, null);

        assertThat(keywords).containsExactly("C++", "Node.js", "Node", "js", "Vue.js", "Vue");
    }

    @Test
    void longChineseSegment_splitsIntoBigrams() {
        assertThat(extract(null, "人工智能算法", null))
                .containsExactly("人工", "工智", "智能", "能算", "算法");
    }

    @Test
    void chineseSkillTerms_keptWholeWithoutBigramNoise() {
        assertThat(extract(Map.of("skills", List.of("分布式系统", "微服务架构", "JVM调优")), null, null))
                .containsExactly("分布式系统", "微服务架构", "JVM调优", "JVM", "调优");
    }

    @Test
    void capsKeywordsAtThirty() {
        StringBuilder title = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            title.append("Skill").append(i).append(' ');
        }

        List<String> keywords = extract(null, title.toString(), null);

        assertThat(keywords).hasSize(30);
        assertThat(keywords).contains("Skill0", "Skill29");
        assertThat(keywords).doesNotContain("Skill30", "Skill39");
    }

    @Test
    void allBlankSources_returnEmptyList() {
        assertThat(extract(null, null, null)).isEmpty();
        assertThat(extract(null, "   ", "")).isEmpty();
        assertThat(extract(json("{\"skills\":[]}"), "开发工程师", "的")).isEmpty();
    }
}
