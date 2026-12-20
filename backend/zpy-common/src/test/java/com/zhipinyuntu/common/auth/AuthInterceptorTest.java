package com.zhipinyuntu.common.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AuthInterceptor 单测：@PublicApi 放行、@InternalApi 校验 X-Internal-Token、缺 Token 401（code 20001）、
 * 有效 Token 写入上下文、请求结束清理。
 */
class AuthInterceptorTest {

    private static final String SECRET = "test-secret-0123456789-0123456789-abcdef";
    private static final String INTERNAL_TOKEN = "test-internal-token";

    private final JwtService jwtService = new JwtService(SECRET, 2);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AuthInterceptor interceptor = new AuthInterceptor(jwtService, objectMapper, INTERNAL_TOKEN);

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    static class DemoController {
        @PublicApi
        public void register() {
        }

        @InternalApi
        public void internalJob() {
        }

        public void me() {
        }
    }

    @PublicApi
    static class PublicController {
        public void anything() {
        }
    }

    @InternalApi
    static class InternalController {
        public void anything() {
        }
    }

    private HandlerMethod handlerMethod(String methodName) throws NoSuchMethodException {
        return new HandlerMethod(new DemoController(), DemoController.class.getMethod(methodName));
    }

    @Test
    void preHandle_publicApiMethod_passesWithoutToken() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/user/auth/register");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, handlerMethod("register"));

        assertThat(allowed).isTrue();
        assertThat(UserContext.get()).isNull();
    }

    @Test
    void preHandle_publicApiClass_passesWithoutToken() throws Exception {
        HandlerMethod handler = new HandlerMethod(new PublicController(),
                PublicController.class.getMethod("anything"));
        boolean allowed = interceptor.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(), handler);
        assertThat(allowed).isTrue();
    }

    @Test
    void preHandle_internalApi_withValidToken_passesWithoutJwt() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/job/internal/jobs/1");
        request.addHeader(AuthInterceptor.INTERNAL_TOKEN_HEADER, INTERNAL_TOKEN);
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, handlerMethod("internalJob"));

        assertThat(allowed).isTrue();
        assertThat(UserContext.get()).isNull();
    }

    @Test
    void preHandle_internalApiClass_withValidToken_passes() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(AuthInterceptor.INTERNAL_TOKEN_HEADER, INTERNAL_TOKEN);
        HandlerMethod handler = new HandlerMethod(new InternalController(),
                InternalController.class.getMethod("anything"));
        boolean allowed = interceptor.preHandle(request, new MockHttpServletResponse(), handler);
        assertThat(allowed).isTrue();
    }

    @Test
    void preHandle_internalApi_missingToken_returns403Code20003() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/job/internal/jobs/1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, handlerMethod("internalJob"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
        JsonNode body = objectMapper.readTree(response.getContentAsString());
        assertThat(body.get("code").asInt()).isEqualTo(20003);
        assertThat(body.get("data").isNull()).isTrue();
    }

    @Test
    void preHandle_internalApi_wrongToken_returns403Code20003() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/job/internal/jobs/1");
        request.addHeader(AuthInterceptor.INTERNAL_TOKEN_HEADER, "wrong-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, handlerMethod("internalJob"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(objectMapper.readTree(response.getContentAsString()).get("code").asInt()).isEqualTo(20003);
    }

    @Test
    void preHandle_internalApi_jwtDoesNotBypassInternalToken() throws Exception {
        String token = jwtService.createToken(1L, "HR").token();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/job/internal/jobs/1");
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, handlerMethod("internalJob"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(objectMapper.readTree(response.getContentAsString()).get("code").asInt()).isEqualTo(20003);
    }

    @Test
    void preHandle_defaultInternalTokenConstructor_usesDevToken() throws Exception {
        AuthInterceptor defaultInterceptor = new AuthInterceptor(jwtService, objectMapper);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(AuthInterceptor.INTERNAL_TOKEN_HEADER, "zpy-internal-dev-token");
        boolean allowed = defaultInterceptor.preHandle(request, new MockHttpServletResponse(),
                handlerMethod("internalJob"));
        assertThat(allowed).isTrue();
    }

    @Test
    void preHandle_missingToken_returns401WithResultJson() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/user/me");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, handlerMethod("me"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).startsWith("application/json");
        JsonNode body = objectMapper.readTree(response.getContentAsString());
        assertThat(body.get("code").asInt()).isEqualTo(20001);
        assertThat(body.get("data").isNull()).isTrue();
        assertThat(body.get("traceId").asText()).isNotBlank();
        assertThat(UserContext.get()).isNull();
    }

    @Test
    void preHandle_invalidToken_returns401() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/user/me");
        request.addHeader("Authorization", "Bearer invalid.token.value");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, handlerMethod("me"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(objectMapper.readTree(response.getContentAsString()).get("code").asInt()).isEqualTo(20001);
    }

    @Test
    void preHandle_validToken_setsUserContext_andAfterCompletionClears() throws Exception {
        String token = jwtService.createToken(99L, "HR").token();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/user/me");
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, handlerMethod("me"));

        assertThat(allowed).isTrue();
        assertThat(UserContext.get()).isEqualTo(new AuthUser(99L, "HR"));
        assertThat(UserContext.requireUid()).isEqualTo(99L);

        interceptor.afterCompletion(request, response, handlerMethod("me"), null);
        assertThat(UserContext.get()).isNull();
    }
}
