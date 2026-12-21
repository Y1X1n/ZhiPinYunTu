package com.zhipinyuntu.user.controller;

import com.zhipinyuntu.common.auth.InternalApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.user.dto.RiskRulesResponse;
import com.zhipinyuntu.user.service.SystemConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * InternalRiskController 单测：@InternalApi 内部敏感词规则接口委托 service。
 */
@ExtendWith(MockitoExtension.class)
class InternalRiskControllerTest {

    @Mock
    private SystemConfigService systemConfigService;

    private InternalRiskController controller;

    @BeforeEach
    void setUp() {
        controller = new InternalRiskController(systemConfigService);
    }

    @Test
    void sensitiveWords_delegatesToService() {
        RiskRulesResponse expected = new RiskRulesResponse(true, true,
                List.of(new RiskRulesResponse.RiskRuleWord("刷单兼职", "传销刷单", "HIGH")));
        when(systemConfigService.internalRiskRules()).thenReturn(expected);

        Result<RiskRulesResponse> result = controller.sensitiveWords();

        assertThat(result.code()).isZero();
        assertThat(result.data()).isSameAs(expected);
    }

    @Test
    void annotatedInternalApi() throws Exception {
        Method method = InternalRiskController.class.getMethod("sensitiveWords");
        assertThat(method.isAnnotationPresent(InternalApi.class)
                || InternalRiskController.class.isAnnotationPresent(InternalApi.class)).isTrue();
    }
}
