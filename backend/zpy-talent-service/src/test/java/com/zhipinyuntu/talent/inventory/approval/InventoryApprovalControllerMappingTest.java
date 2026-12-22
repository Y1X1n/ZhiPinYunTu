package com.zhipinyuntu.talent.inventory.approval;

import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.talent.controller.inventory.approval.InventoryApprovalController;
import com.zhipinyuntu.talent.controller.inventory.approval.InventoryInsightInternalController;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 纯反射路由契约测试（不启动 Spring/Tomcat）：确保端点路径与契约/E2E 完全一致且不与导入代理重叠。
 */
class InventoryApprovalControllerMappingTest {

    @Test
    void externalControllerRoutesMatchFrontendAndE2E() {
        RequestMapping classMapping = InventoryApprovalController.class.getAnnotation(RequestMapping.class);
        assertThat(classMapping).isNotNull();
        assertThat(classMapping.value()).containsExactly("/api/talent/inventory/batches/{batchId}");

        List<String> routes = routesOf(InventoryApprovalController.class, classMapping.value()[0]);
        assertThat(routes).containsExactlyInAnyOrder(
                "GET /api/talent/inventory/batches/{batchId}/calibrations",
                "PUT /api/talent/inventory/batches/{batchId}/calibrations/{employeeNo}",
                "POST /api/talent/inventory/batches/{batchId}/submit",
                "POST /api/talent/inventory/batches/{batchId}/withdraw",
                "POST /api/talent/inventory/batches/{batchId}/approve",
                "POST /api/talent/inventory/batches/{batchId}/reject",
                "GET /api/talent/inventory/batches/{batchId}/approvals",
                "POST /api/talent/inventory/batches/{batchId}/insights",
                "GET /api/talent/inventory/batches/{batchId}/insights");

        // 不抢占导入/批次/统计代理端点
        assertThat(routes).noneMatch(r -> r.endsWith("/imports") || r.endsWith("/stats")
                || r.endsWith("/issues") || r.equals("GET /api/talent/inventory/batches/{batchId}"));

        for (Method m : InventoryApprovalController.class.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isPublic(m.getModifiers())) {
                assertThat(m.getReturnType()).isEqualTo(Result.class);
            }
        }
    }

    @Test
    void internalControllerHasInternalApiAnnotationAndExactHubPaths() {
        assertThat(InventoryInsightInternalController.class.getAnnotation(InternalApi.class)).isNotNull();
        RequestMapping classMapping = InventoryInsightInternalController.class.getAnnotation(RequestMapping.class);
        assertThat(classMapping.value()).containsExactly("/api/talent/internal/inventory-batches");

        List<String> routes = routesOf(InventoryInsightInternalController.class, classMapping.value()[0]);
        assertThat(routes).containsExactlyInAnyOrder(
                "GET /api/talent/internal/inventory-batches/{batchId}/insight-input",
                "POST /api/talent/internal/inventory-batches/{batchId}/insight-result");
    }

    private List<String> routesOf(Class<?> controller, String base) {
        List<String> routes = new ArrayList<>();
        for (Method m : controller.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isPublic(m.getModifiers())) {
                continue;
            }
            GetMapping get = m.getAnnotation(GetMapping.class);
            PostMapping post = m.getAnnotation(PostMapping.class);
            PutMapping put = m.getAnnotation(PutMapping.class);
            if (get != null) {
                routes.add("GET " + join(base, get.value()[0]));
            } else if (post != null) {
                routes.add("POST " + join(base, post.value()[0]));
            } else if (put != null) {
                routes.add("PUT " + join(base, put.value()[0]));
            }
        }
        return routes;
    }

    private String join(String base, String sub) {
        return base + (sub.startsWith("/") ? sub : "/" + sub);
    }
}
