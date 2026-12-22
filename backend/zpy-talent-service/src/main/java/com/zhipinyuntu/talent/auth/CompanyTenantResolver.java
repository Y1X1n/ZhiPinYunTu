package com.zhipinyuntu.talent.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class CompanyTenantResolver implements TenantCompanyResolver {

    private static final Logger log = LoggerFactory.getLogger(CompanyTenantResolver.class);
    private static final long CACHE_TTL_MILLIS = 30_000L;
    private static final int MAX_CACHE_SIZE = 1000;

    private record CachedEntry(TenantCompanyInfo info, long cachedAtMillis) {
    }

    private final String baseUrl;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Map<Long, CachedEntry> cache = new ConcurrentHashMap<>();

    public CompanyTenantResolver(
            @Value("${zpy.company-service-url:http://127.0.0.1:8102}") String companyServiceUrl,
            ObjectMapper objectMapper) {
        this.baseUrl = companyServiceUrl.endsWith("/")
                ? companyServiceUrl.substring(0, companyServiceUrl.length() - 1) : companyServiceUrl;
        this.objectMapper = objectMapper;
        // 内网明文 HTTP 固定 HTTP/1.1，避免 JDK 默认 HTTP_2 h2c 升级头被对端服务误判而丢弃请求体
        this.httpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();
    }

    @Override
    public TenantCompanyInfo resolveMine() {
        long uid = UserContext.requireUid();
        long now = System.currentTimeMillis();
        CachedEntry cached = cache.get(uid);
        if (cached != null && now - cached.cachedAtMillis() < CACHE_TTL_MILLIS) {
            return cached.info();
        }
        String authorization = currentAuthorization();
        if (authorization == null || authorization.isBlank()) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/company/companies/mine"))
                .timeout(Duration.ofSeconds(5))
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode root = objectMapper.readTree(response.body());
            int code = root.path("code").asInt(-1);
            if (response.statusCode() == 401 || code == CommonErrorCode.UNAUTHENTICATED.code()) {
                throw new BizException(CommonErrorCode.UNAUTHENTICATED);
            }
            if (response.statusCode() == 403 || code == CommonErrorCode.FORBIDDEN.code()) {
                throw new BizException(CommonErrorCode.FORBIDDEN);
            }
            if (response.statusCode() >= 200 && response.statusCode() < 300 && code == 0) {
                JsonNode data = root.get("data");
                if (data == null || data.isNull() || !data.hasNonNull("id")) {
                    return null;
                }
                long companyId = data.get("id").asLong(0L);
                String myRole = data.path("myRole").asText("MEMBER");
                if (companyId <= 0) {
                    return null;
                }
                if (cache.size() > MAX_CACHE_SIZE) {
                    cache.clear();
                }
                TenantCompanyInfo info = new TenantCompanyInfo(companyId, myRole);
                cache.put(uid, new CachedEntry(info, now));
                return info;
            }
            log.warn("查询我的公司失败 status={} code={}", response.statusCode(), code);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("调用 company-service 异常: {}", ex.getClass().getSimpleName());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
    }

    private String currentAuthorization() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
        }
        return null;
    }
}
