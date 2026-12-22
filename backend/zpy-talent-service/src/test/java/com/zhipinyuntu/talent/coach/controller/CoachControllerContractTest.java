package com.zhipinyuntu.talent.coach.controller;

import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.controller.coach.CoachController;
import com.zhipinyuntu.talent.controller.coach.CoachInternalController;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class CoachControllerContractTest {

    @Test
    void externalControllerHasBasePathAndAllCoachTsEndpoints() {
        RequestMapping base = CoachController.class.getAnnotation(RequestMapping.class);
        assertThat(base).isNotNull();
        assertThat(base.value()).containsExactly("/api/talent/coach");
        assertThat(CoachController.class.getAnnotation(InternalApi.class)).isNull();

        Set<String> gets = mappings(GetMapping.class);
        Set<String> posts = mappings(PostMapping.class);
        assertThat(gets).contains(
                "/scenarios", "/candidates", "/sessions", "/sessions/{id}", "/sessions/{id}/audio", "/sessions/{id}/report");
        assertThat(posts).contains(
                "/candidates", "/candidates/parse-resume", "/sessions", "/sessions/{id}/start",
                "/sessions/{id}/transcribe", "/sessions/{id}/turns", "/sessions/{id}/tts",
                "/sessions/{id}/finish", "/sessions/{id}/abort", "/sessions/{id}/report/retry",
                "/sessions/{id}/report/resume", "/sessions/{id}/reviews");
    }

    @Test
    void internalControllerIsInternalApiAndMatchesHubUrls() {
        RequestMapping base = CoachInternalController.class.getAnnotation(RequestMapping.class);
        assertThat(base).isNotNull();
        assertThat(base.value()).containsExactly("/api/talent/internal/coach-sessions");
        assertThat(CoachInternalController.class.getAnnotation(InternalApi.class)).isNotNull();

        Set<String> gets = mappingsOf(CoachInternalController.class, GetMapping.class);
        Set<String> posts = mappingsOf(CoachInternalController.class, PostMapping.class);
        assertThat(gets).containsExactly("/{id}/eval-input");
        assertThat(posts).containsExactly("/{id}/report-result");

        // 内部接口返回 Result 包装（Hub 只认 code==0 并取 data）
        for (Method m : CoachInternalController.class.getDeclaredMethods()) {
            if (m.getAnnotation(GetMapping.class) != null || m.getAnnotation(PostMapping.class) != null) {
                assertThat(m.getReturnType()).isEqualTo(Result.class);
            }
        }
    }

    private Set<String> mappings(Class<? extends java.lang.annotation.Annotation> ann) {
        return mappingsOf(CoachController.class, ann);
    }

    private Set<String> mappingsOf(Class<?> type, Class<? extends java.lang.annotation.Annotation> ann) {
        Set<String> out = new HashSet<>();
        for (Method m : type.getDeclaredMethods()) {
            if (ann == GetMapping.class && m.getAnnotation(GetMapping.class) != null) {
                out.addAll(Arrays.asList(m.getAnnotation(GetMapping.class).value()));
            }
            if (ann == PostMapping.class && m.getAnnotation(PostMapping.class) != null) {
                out.addAll(Arrays.asList(m.getAnnotation(PostMapping.class).value()));
            }
        }
        return out.stream().filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }
}
