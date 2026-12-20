package com.zhipinyuntu.company.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Optional;

/**
 * user-service 客户端（M5_CONTRACTS §1.1 / §1.2）。
 *
 * <p>调用内部接口 {@code GET /api/user/internal/users/by-phone/{phone}}（带 {@code X-Internal-Token}）：
 * 用户不存在、业务错误、服务不可用 / 超时一律返回 {@link Optional#empty()}，
 * 由调用方统一映射 21001（M5_CONTRACTS §1.2：不存在 / 调用失败 → 21001）。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class UserClient {

    private static final Logger log = LoggerFactory.getLogger(UserClient.class);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String internalToken;

    public UserClient(@Qualifier("userRestClient") RestClient restClient, ObjectMapper objectMapper,
                      @Value("${zpy.internal-token:${INTERNAL_TOKEN:zpy-internal-dev-token}}") String internalToken) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
        this.internalToken = internalToken;
    }

    /**
     * 按手机号查询用户。
     *
     * @param phone 11 位手机号
     * @return 用户信息；不存在 / 调用失败 / 返回异常时返回 {@link Optional#empty()}
     */
    public Optional<UserInfo> findByPhone(String phone) {
        String raw;
        try {
            raw = restClient.get()
                    .uri("/api/user/internal/users/by-phone/{phone}", phone)
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientException ex) {
            log.warn("调用 user-service 按手机号查询用户失败: {}", ex.getMessage());
            return Optional.empty();
        }
        try {
            JsonNode root = objectMapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            int code = root.path("code").asInt(-1);
            if (code != 0) {
                log.info("user-service 按手机号查询用户无结果: code={}", code);
                return Optional.empty();
            }
            JsonNode data = root.path("data");
            if (!data.isObject()) {
                return Optional.empty();
            }
            long id = data.path("id").asLong(0L);
            if (id <= 0L) {
                return Optional.empty();
            }
            return Optional.of(new UserInfo(
                    id,
                    textOrNull(data.get("nickname")),
                    textOrNull(data.get("phone")),
                    textOrNull(data.get("role")),
                    textOrNull(data.get("status"))));
        } catch (JsonProcessingException ex) {
            log.warn("解析 user-service 响应失败: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText("");
        return text.isBlank() ? null : text;
    }

    /**
     * 用户信息快照（user-service 内部接口返回子集）。
     *
     * @param id       用户 id
     * @param nickname 昵称
     * @param phone    手机号
     * @param role     角色（SEEKER / HR / ADMIN）
     * @param status   状态（ACTIVE / DISABLED）
     */
    public record UserInfo(long id, String nickname, String phone, String role, String status) {
    }
}
