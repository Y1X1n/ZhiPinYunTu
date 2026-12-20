package com.zhipinyuntu.common.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.error.ErrorCode;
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
import java.security.MessageDigest;

/**
 * 登录态校验拦截器（各业务服务二次鉴权，DEV_STANDARDS §4.3 / §4.6）。
 *
 * <ul>
 *   <li>标注 {@link InternalApi} 的接口（方法或类）：校验请求头 {@code X-Internal-Token} 等于
 *       配置的内部 Token（{@code ${INTERNAL_TOKEN:zpy-internal-dev-token}}）才放行，不要求 JWT；
 *       不匹配返回 HTTP 403 + {@code Result} JSON（code 20003）；</li>
 *   <li>标注 {@link PublicApi} 的接口（方法或类）直接放行；</li>
 *   <li>其余接口要求请求头 {@code Authorization: Bearer <token>}，解析成功则写入 {@link UserContext}；</li>
 *   <li>缺失 / 无效 / 过期 / 篡改一律返回 HTTP 401 + {@code Result} JSON（code 20001，含 traceId）；</li>
 *   <li>请求结束（afterCompletion）清理 ThreadLocal，避免线程复用串号。</li>
 * </ul>
 *
 * <p>拦截路径由 {@code ZpyCommonAutoConfiguration} 中的 {@code WebMvcConfigurer} 配置：
 * 拦截 {@code /api/**}，排除 {@code /api/*&#47;health}、{@code /actuator/**}、{@code /error}。</p>
 *
 * @author zhipinyuntu
 */
public class AuthInterceptor implements HandlerInterceptor {

    /** Authorization 请求头 Bearer 前缀。 */
    public static final String BEARER_PREFIX = "Bearer ";
    /** 内部接口鉴权请求头（DEV_STANDARDS §4.6）。 */
    public static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";
    /** 内部接口默认 Token（仅供本地开发；生产通过环境变量 INTERNAL_TOKEN 覆盖）。 */
    public static final String DEFAULT_INTERNAL_TOKEN = "zpy-internal-dev-token";

    private final JwtService jwtService;
    private final ObjectMapper objectMapper;
    private final String internalToken;

    public AuthInterceptor(JwtService jwtService, ObjectMapper objectMapper) {
        this(jwtService, objectMapper, DEFAULT_INTERNAL_TOKEN);
    }

    /**
     * @param internalToken 内部接口 Token（{@code ${INTERNAL_TOKEN:zpy-internal-dev-token}}），为空时回退默认值
     */
    public AuthInterceptor(JwtService jwtService, ObjectMapper objectMapper, String internalToken) {
        this.jwtService = jwtService;
        this.objectMapper = objectMapper;
        this.internalToken = (internalToken == null || internalToken.isBlank())
                ? DEFAULT_INTERNAL_TOKEN : internalToken;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        // 防御：上一次请求若异常未清理，先重置
        UserContext.clear();
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        // 1) 内部接口：校验 X-Internal-Token（不要求 JWT）
        if (isInternalApi(handlerMethod)) {
            if (!internalTokenMatches(request.getHeader(INTERNAL_TOKEN_HEADER))) {
                writeError(response, HttpServletResponse.SC_FORBIDDEN, CommonErrorCode.FORBIDDEN);
                return false;
            }
            return true;
        }
        // 2) 公开接口：免登录
        if (isPublicApi(handlerMethod)) {
            return true;
        }
        // 3) 普通接口：JWT 校验
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || header.length() <= BEARER_PREFIX.length()
                || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED, CommonErrorCode.UNAUTHENTICATED);
            return false;
        }
        String token = header.substring(BEARER_PREFIX.length()).trim();
        try {
            AuthUser user = jwtService.parse(token);
            UserContext.set(user);
            return true;
        } catch (BizException ex) {
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED, CommonErrorCode.UNAUTHENTICATED);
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

    private boolean isInternalApi(HandlerMethod handlerMethod) {
        return handlerMethod.hasMethodAnnotation(InternalApi.class)
                || AnnotatedElementUtils.hasAnnotation(handlerMethod.getBeanType(), InternalApi.class);
    }

    private boolean internalTokenMatches(String provided) {
        if (provided == null) {
            return false;
        }
        return MessageDigest.isEqual(internalToken.getBytes(StandardCharsets.UTF_8),
                provided.trim().getBytes(StandardCharsets.UTF_8));
    }

    private void writeError(HttpServletResponse response, int status, ErrorCode errorCode) throws IOException {
        Result<Void> body = Result.fail(errorCode);
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), body);
    }
}
