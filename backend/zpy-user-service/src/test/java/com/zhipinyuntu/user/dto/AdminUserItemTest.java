package com.zhipinyuntu.user.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.zhipinyuntu.user.domain.User;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AdminUserItem 序列化单测：JSON 只含契约字段（id/phone/nickname/avatarUrl/role/status/createdAt），
 * 绝不包含 passwordHash / password 字段。
 */
class AdminUserItemTest {

    @Test
    void jsonContainsContractFieldsOnlyAndNeverPassword() throws Exception {
        Instant created = Instant.parse("2026-12-20T02:00:00Z");
        User user = new User(7L, "13800001111", "$2a$10$secret-bcrypt-hash", "小红",
                "https://cdn.example.com/a.png", "HR", "ACTIVE", null, null, null, created, created);

        // 与 Spring Boot 默认 Jackson 配置一致：日期时间输出 ISO-8601 字符串（非时间戳）
        ObjectMapper mapper = new ObjectMapper()
                .findAndRegisterModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        String json = mapper.writeValueAsString(AdminUserItem.from(user));
        JsonNode node = mapper.readTree(json);

        assertThat(node.size()).isEqualTo(7);
        assertThat(node.get("id").asLong()).isEqualTo(7L);
        assertThat(node.get("phone").asText()).isEqualTo("13800001111");
        assertThat(node.get("nickname").asText()).isEqualTo("小红");
        assertThat(node.get("avatarUrl").asText()).isEqualTo("https://cdn.example.com/a.png");
        assertThat(node.get("role").asText()).isEqualTo("HR");
        assertThat(node.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(node.get("createdAt").isTextual()).isTrue();
        assertThat(OffsetDateTime.parse(node.get("createdAt").asText()).toInstant()).isEqualTo(created);
        assertThat(node.has("passwordHash")).isFalse();
        assertThat(node.has("password_hash")).isFalse();
        assertThat(json.toLowerCase()).doesNotContain("password");
        assertThat(json).doesNotContain("secret-bcrypt-hash");
    }
}
