package com.zhipinyuntu.notify.client;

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
 * user-service 内部联系方式客户端（M8_CONTRACTS §3.3）。
 *
 * <p>调用 {@code GET /api/user/internal/users/{id}/contact}（带 {@code X-Internal-Token}，连接 1s / 读取 2s），
 * 返回 {@code {id, phone, email, nickname, status}} 中的联系方式子集。用户不存在 / 业务错误 / 服务不可用 / 超时
 * 一律返回 {@link Optional#empty()}；日志不打印明文手机号或邮箱。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class UserContactClient {

    private static final Logger log = LoggerFactory.getLogger(UserContactClient.class);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String internalToken;

    public UserContactClient(@Qualifier("userRestClient") RestClient restClient, ObjectMapper objectMapper,
                             @Value("${zpy.internal-token:${INTERNAL_TOKEN:zpy-internal-dev-token}}") String internalToken) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
        this.internalToken = internalToken;
    }

    /**
     * 查询用户联系方式（best-effort）。
     *
     * @param userId 用户 id
     * @return 联系方式；任何失败返回 {@link Optional#empty()}
     */
    public Optional<UserContact> findContact(long userId) {
        if (userId <= 0) {
            return Optional.empty();
        }
        String raw;
        try {
            raw = restClient.get()
                    .uri("/api/user/internal/users/{id}/contact", userId)
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientException ex) {
            log.warn("调用 user-service 查询用户联系方式失败 userId={}: {}", userId, ex.getMessage());
            return Optional.empty();
        }
        try {
            JsonNode root = objectMapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            int code = root.path("code").asInt(-1);
            if (code != 0) {
                log.info("user-service 查询用户联系方式无结果 userId={} code={}", userId, code);
                return Optional.empty();
            }
            JsonNode data = root.path("data");
            if (!data.isObject()) {
                return Optional.empty();
            }
            return Optional.of(new UserContact(
                    textOrNull(data.get("email")),
                    textOrNull(data.get("phone")),
                    textOrNull(data.get("nickname"))));
        } catch (JsonProcessingException ex) {
            log.warn("解析 user-service 联系方式响应失败 userId={}: {}", userId, ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText("");
        return text.isBlank() ? null : text.trim();
    }

    /**
     * 用户联系方式快照（user-service 内部接口返回子集；字段可为 null）。
     *
     * @param email    邮箱
     * @param phone    手机号
     * @param nickname 昵称
     */
    public record UserContact(String email, String phone, String nickname) {
    }
}
