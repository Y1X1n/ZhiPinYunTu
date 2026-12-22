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
}
