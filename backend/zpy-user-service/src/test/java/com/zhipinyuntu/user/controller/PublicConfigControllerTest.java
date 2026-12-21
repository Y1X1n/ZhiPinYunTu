package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.PublicApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.AnnouncementActiveItem;
import com.zhipinyuntu.user.service.SystemConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * PublicConfigController 单测：@PublicApi 公开读接口委托 service（数据字典仅启用项 / 生效公告）。
 */
@ExtendWith(MockitoExtension.class)
class PublicConfigControllerTest {

    @Mock
    private SystemConfigService systemConfigService;

    private PublicConfigController controller;

    @BeforeEach
    void setUp() {
        controller = new PublicConfigController(systemConfigService);
    }

    @Test
    void dicts_returnsEnabledItemsMap() {
        Map<String, List<String>> expected = new LinkedHashMap<>();
        expected.put("job_category", List.of("技术", "产品"));
        expected.put("industry", List.of());
        expected.put("city", List.of("北京"));
        expected.put("education", List.of());
        expected.put("experience", List.of());
        when(systemConfigService.publicDicts()).thenReturn(expected);

        Result<Map<String, List<String>>> result = controller.dicts();

        assertThat(result.code()).isZero();
        assertThat(result.data().keySet())
                .containsExactly("job_category", "industry", "city", "education", "experience");
        assertThat(result.data().get("job_category")).containsExactly("技术", "产品");
    }

    @Test
    void activeAnnouncements_returnsList() {
        AnnouncementActiveItem item = new AnnouncementActiveItem(1L, "公告", "内容", "BANNER", "/jobs",
                OffsetDateTime.parse("2026-12-21T10:00:00+08:00"), null);
        when(systemConfigService.activeAnnouncements()).thenReturn(List.of(item));

        Result<List<AnnouncementActiveItem>> result = controller.activeAnnouncements();

        assertThat(result.code()).isZero();
        assertThat(result.data()).containsExactly(item);
    }

    @Test
    void endpointsAnnotatedPublicApi() throws Exception {
        Method dicts = PublicConfigController.class.getMethod("dicts");
        Method active = PublicConfigController.class.getMethod("activeAnnouncements");
        assertThat(dicts.isAnnotationPresent(PublicApi.class)).isTrue();
        assertThat(active.isAnnotationPresent(PublicApi.class)).isTrue();
    }
}
