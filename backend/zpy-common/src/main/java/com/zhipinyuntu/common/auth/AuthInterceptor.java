package com.zhipinyuntu.common.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.Result;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 登录态校验拦截器（各业务服务二次鉴权，DEV_STANDARDS §4.3 / §4.6）。
 *
 * <ul>
 *   <li>标注 {@link PublicApi} 的接口（方法或类）直接放行；</li>
 *   <li>其余接口要求请求头 {@code Authorization: Bearer <token>}，解析成功则写入 {@link UserContext}；</li>
 *   <li>缺失 / 无效 / 过期 / 篡改一律返回 HTTP 401 + {@code Result} JSON（code 20001，含 traceId）；</li>
 *   <li>请求结束（afterCompletion）清理 ThreadLocal，避免线程复用串号。</li>
 * </ul>
 *
 * <p>拦截路径由 {@code ZpyCommonAutoConfiguration} 中的 {@code WebMvcConfigurer} 配置：
 * 拦截 {@code /api/**}，排除 {@code /api/*}{@code /health}、{@code /actuator/**}、{@code /error}。</p>
 *
 * @author zhipinyuntu
 */
public class AuthInterceptor implements HandlerInterceptor {

    /** Authorization 请求头 Bearer 前缀。 */
    public static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;
    private final ObjectMapper objectMapper;

    public AuthInterceptor(JwtService jwtService, ObjectMapper objectMapper) {
        this.jwtService = jwtService;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        // 防御：上一次请求若异常未清理，先重置
        UserContext.clear();
        if (!(handler instanceof HandlerMethod handlerMethod) || isPublicApi(handlerMethod)) {
            return true;
        }
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || header.length() <= BEARER_PREFIX.length()
                || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            writeUnauthorized(response);
            return false;
        }
        String token = header.substring(BEARER_PREFIX.length()).trim();
        try {
            AuthUser user = jwtService.parse(token);
            UserContext.set(user);
            return true;
        } catch (BizException ex) {
            writeUnauthorized(response);
            return false;
        }
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                                Exception ex) {
        UserContext.clear();
    }

    private boolean isPublicApi(HandlerMethod handlerMethod) {
        return handlerMethod.hasMethodAnnotation(PublicApi.class)
                || AnnotatedElementUtils.hasAnnotation(handlerMethod.getBeanType(), PublicApi.class);
    }

    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        Result<Void> body = Result.fail(CommonErrorCode.UNAUTHENTICATED);
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), body);
    }
}
