package com.zhipinyuntu.gateway.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class InternalBoundaryFilterTest {

    private final InternalBoundaryFilter filter = new InternalBoundaryFilter(new ObjectMapper());

    @Test
    void blocksAllPrivatePrefixesRegardlessOfAuthorizationHeader() {
        String[] paths = {
                "/api/talent/internal/coach-sessions/1/report-result",
                "/api/talent/internal/",
                "/api/ai/coach/turn",
                "/api/ai/talent-kb/search",
                "/api/ai/talent-insight/inventory",
                "/api/ai/talent-insight/development"
        };
        for (String path : paths) {
            for (String auth : new String[]{null, "Bearer whatever"}) {
                MockServerHttpRequest.BaseBuilder<?> builder = MockServerHttpRequest.post(path);
                if (auth != null) {
                    builder.header("Authorization", auth);
                }
                MockServerWebExchange exchange = MockServerWebExchange.from(builder.build());
                AtomicBoolean called = new AtomicBoolean(false);
                filter.filter(exchange, e -> {
                    called.set(true);
                    return Mono.empty();
                }).block();
                assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
                assertThat(called.get()).isFalse();
            }
        }
    }

    @Test
    void allowsPublicTalentBusinessAndHealthPaths() {
        String[] paths = {"/api/talent/health", "/api/talent/me/context", "/api/talent/coach/sessions"};
        for (String path : paths) {
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
            AtomicBoolean called = new AtomicBoolean(false);
            filter.filter(exchange, e -> {
                called.set(true);
                return Mono.empty();
            }).block();
            assertThat(called.get()).isTrue();
        }
    }

    @Test
    void blocksInternalEndpointsOfEveryServiceNotOnlyTalent() {
        String[] paths = {
                "/api/application/internal/interview-invites/1/report",
                "/api/application/internal/interview-invites/1/match-result",
                "/api/job/internal/jobs/9/apply-count",
                "/api/user/internal/risk/sensitive-words",
                "/api/company/internal/companies/3",
                "/api/hub/internal/tasks"
        };
        for (String path : paths) {
            MockServerWebExchange exchange = MockServerWebExchange.from(
                    MockServerHttpRequest.post(path).header("X-Internal-Token", "zpy-internal-dev-token").build());
            filter.filter(exchange, e -> Mono.empty()).block();
            assertThat(exchange.getResponse().getStatusCode()).as(path).isEqualTo(HttpStatus.FORBIDDEN);
        }
    }

    @Test
    void blocksHubOnlyAiWriteEndpointsButKeepsGatewayTestedOnesReachable() {
        for (String path : new String[]{"/api/ai/kg/build", "/api/ai/matching/evaluate",
                "/api/ai/interview/questions", "/api/ai/interview/score", "/api/ai/interview/report"}) {
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post(path).build());
            filter.filter(exchange, e -> Mono.empty()).block();
            assertThat(exchange.getResponse().getStatusCode()).as(path).isEqualTo(HttpStatus.FORBIDDEN);
        }
        // kg/recall 为登录态公开接口；matching/embed|recommend 由 AI 服务自行校验内部 Token（回归用例断言其 403 FORBIDDEN 响应体）
        for (String path : new String[]{"/api/ai/kg/recall", "/api/ai/matching/embed", "/api/ai/matching/embed/remove",
                "/api/ai/matching/recommend", "/api/ai/qa/chat", "/api/ai/resume/parse"}) {
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post(path).build());
            AtomicBoolean called = new AtomicBoolean(false);
            filter.filter(exchange, e -> {
                called.set(true);
                return Mono.empty();
            }).block();
            assertThat(called.get()).as(path).isTrue();
        }
    }

    @Test
    void normalizesDotSegmentsAndDuplicateSlashesBeforeMatching() {
        String[][] cases = {
                {"/api/talent/./internal/coach-sessions/1/report-result", "/api/talent/internal/coach-sessions/1/report-result"},
                {"/api/talent//internal//x", "/api/talent/internal/x"},
                {"/api/job/x/../internal/jobs/9/apply-count", "/api/job/internal/jobs/9/apply-count"},
                {"/api/ai//kg/./build", "/api/ai/kg/build"},
                {"/api/talent/me/context/", "/api/talent/me/context"}
        };
        for (String[] c : cases) {
            assertThat(InternalBoundaryFilter.normalize(c[0])).as(c[0]).isEqualTo(c[1]);
        }
        for (String[] c : cases) {
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post(c[0]).build());
            AtomicBoolean called = new AtomicBoolean(false);
            filter.filter(exchange, e -> {
                called.set(true);
                return Mono.empty();
            }).block();
            boolean internal = InternalBoundaryFilter.isBlocked(c[1]);
            assertThat(called.get()).as(c[0]).isEqualTo(!internal);
            if (internal) {
                assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            }
        }
        // 业务路径里的 .. 不会误伤正常接口
        assertThat(InternalBoundaryFilter.isBlocked("/api/talent/coach/sessions")).isFalse();
    }
}
