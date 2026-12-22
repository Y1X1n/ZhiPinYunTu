package com.zhipinyuntu.talent.coach.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.talent.coach.JsonSupport;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CoachResumeSanitizerTest {

    private final CoachResumeSanitizer sanitizer = new CoachResumeSanitizer();

    @Test
    void sanitizeResume_removesSensitiveFieldsAndMasksPhoneAndReplacesName() {
        Map<String, Object> raw = Map.of(
                "basic", Map.of("name", "王小明", "phone", "13812345678", "email", "xm@example.com",
                        "gender", "男", "birthday", "1998-01-01", "ethnicity", "汉族"),
                "age", 26,
                "maritalStatus", "已婚",
                "photoUrl", "http://x/photo.jpg",
                "educations", List.of(Map.of("school", "某大学", "major", "金融", "degree", "硕士", "name", "王小明", "phone", "13812345678")),
                "experiences", List.of(Map.of("company", "某券商", "title", "实习生", "description", "王小明参与了 IPO 项目，联系电话 13987654321")),
                "projects", List.of(Map.of("name", "项目A", "role", "成员", "description", "邮箱 xm@example.com 联系")),
                "skills", List.of("Excel", "财务分析"),
                "selfEvaluation", "认真踏实");
        Map<String, Object> clean = sanitizer.sanitizeResume(raw, "候选人 C-7777", "C-7777");
        String json = JsonSupport.toJson(clean);

        assertThat(clean).doesNotContainKeys("basic", "age", "maritalStatus", "photoUrl", "gender", "phone", "email", "name");
        assertThat(json).doesNotContain("王小明", "13812345678", "13987654321", "xm@example.com", "已婚", "photo");
        assertThat(json).contains("候选人 C-7777").contains("已隐去");
        @SuppressWarnings("unchecked")
        Map<String, Object> edu = ((List<Map<String, Object>>) clean.get("educations")).get(0);
        assertThat(edu.keySet()).isSubsetOf(Set.of("school", "major", "degree", "startDate", "endDate"));
    }

    @Test
    void validateHiddenLayers_duplicateFactKeyRejected() {
        List<Map<String, Object>> layers = new ArrayList<>();
        layers.add(Map.of("factKey", "F1", "triggerTags", List.of("S_BACKGROUND"), "layerText", "背景细节"));
        layers.add(Map.of("factKey", "F1", "triggerTags", List.of("T_GOAL"), "layerText", "目标细节"));
        assertThatThrownBy(() -> sanitizer.validateHiddenLayers(layers, Set.of()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    @Test
    void validateHiddenLayers_invalidOrEmptyTriggerTagsRejected() {
        assertThatThrownBy(() -> sanitizer.validateHiddenLayers(List.of(
                Map.of("factKey", "F1", "triggerTags", List.of("BAD_TAG"), "layerText", "文本")), Set.of()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> sanitizer.validateHiddenLayers(List.of(
                Map.of("factKey", "F1", "triggerTags", List.of(), "layerText", "文本")), Set.of()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        assertThatThrownBy(() -> sanitizer.validateHiddenLayers(List.of(
                Map.of("factKey", "F1", "triggerTags", List.of("S_BACKGROUND"), "layerText", "  ")), Set.of()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    @Test
    void validateHiddenLayers_allowsEmptyListForFormSupplementAndCollisionWithPublicFactRejected() {
        assertThat(sanitizer.validateHiddenLayers(null, Set.of())).isEmpty();
        assertThat(sanitizer.validateHiddenLayers(List.of(), Set.of("PUB_1"))).isEmpty();
        assertThatThrownBy(() -> sanitizer.validateHiddenLayers(List.of(
                Map.of("factKey", "PUB_1", "triggerTags", List.of("S_BACKGROUND"), "layerText", "背景")), Set.of("PUB_1")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }

    @Test
    void normalizeConcerns_assignsStableConcernCodes() {
        List<Map<String, Object>> out = sanitizer.normalizeConcerns(List.of(
                Map.of("questionHint", "新人培养机制如何？"),
                Map.of("question", "团队氛围怎样？")));
        assertThat(out).hasSize(2);
        assertThat(out.get(0)).containsEntry("concernCode", "C1").containsEntry("questionHint", "新人培养机制如何？");
        assertThat(out.get(1)).containsEntry("concernCode", "C2");
    }
}
