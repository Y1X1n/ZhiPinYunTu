package com.zhipinyuntu.talent.development;

import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.talent.controller.development.DevEmployeeController;
import com.zhipinyuntu.talent.controller.development.DevInternalController;
import com.zhipinyuntu.talent.controller.development.DevPlanController;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 校验 Controller 路由与 development.ts 封装及契约 §4/§5/§7.1 严格一致（纯反射检查，不启动容器）。
 */
class DevControllerMappingTest {

    @Test
    void devExternalEndpointsMatchDevelopmentTsPaths() {
        assertThat(DevEmployeeController.class.getAnnotation(RequestMapping.class).value())
                .containsExactly("/api/talent/dev");
        assertThat(DevPlanController.class.getAnnotation(RequestMapping.class).value())
                .containsExactly("/api/talent/dev/plans");

        List<String> routes = new ArrayList<>();
        routes.addAll(mappingsOf(DevEmployeeController.class));
        routes.addAll(mappingsOf(DevPlanController.class));

        assertThat(routes).contains(
                "GET /api/talent/dev/my/wish",
                "POST /api/talent/dev/my/wish",
                "POST /api/talent/dev/my/wish/withdraw",
                "GET /api/talent/dev/my/plans",
                "GET /api/talent/dev/employees",
                "GET /api/talent/dev/employees/{employeeId}",
                "POST /api/talent/dev/employees/{employeeId}/projects",
                "GET /api/talent/dev/employees/{employeeId}/wishes",
                "POST /api/talent/dev/employees/{employeeId}/wishes/record",
                "GET /api/talent/dev/plans",
                "POST /api/talent/dev/plans",
                "GET /api/talent/dev/plans/{id}",
                "PUT /api/talent/dev/plans/{id}/draft",
                "POST /api/talent/dev/plans/{id}/confirm",
                "GET /api/talent/dev/plans/{id}/revisions",
                "POST /api/talent/dev/plans/{id}/revisions/{revision}/restore",
                "POST /api/talent/dev/plans/{id}/communications",
                "GET /api/talent/dev/plans/{id}/export"
        );
    }

    @Test
    void internalControllerHasInternalApiAndExactPaths() {
        InternalApi internal = DevInternalController.class.getAnnotation(InternalApi.class);
        assertThat(internal).isNotNull();
        assertThat(DevInternalController.class.getAnnotation(RequestMapping.class).value())
                .containsExactly("/api/talent/internal/dev-plans");

        List<String> routes = mappingsOf(DevInternalController.class);
        assertThat(routes).contains(
                "GET /api/talent/internal/dev-plans/{id}/ai-input",
                "POST /api/talent/internal/dev-plans/{id}/ai-result"
        );
    }

    private static List<String> mappingsOf(Class<?> controllerClass) {
        String base = controllerClass.getAnnotation(RequestMapping.class).value()[0];
        List<String> routes = new ArrayList<>();
        for (Method m : controllerClass.getDeclaredMethods()) {
            GetMapping get = m.getAnnotation(GetMapping.class);
            PostMapping post = m.getAnnotation(PostMapping.class);
            PutMapping put = m.getAnnotation(PutMapping.class);
            if (get != null) {
                routes.add("GET " + join(base, get.value()));
            }
            if (post != null) {
                routes.add("POST " + join(base, post.value()));
            }
            if (put != null) {
                routes.add("PUT " + join(base, put.value()));
            }
        }
        return routes;
    }

    private static String join(String base, String[] paths) {
        String sub = paths.length == 0 ? "" : paths[0];
        String full = base + (sub.isEmpty() ? "" : sub);
        return full.replace("//", "/");
    }
}
