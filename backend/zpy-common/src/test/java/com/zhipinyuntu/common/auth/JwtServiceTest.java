package com.zhipinyuntu.common.auth;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * JwtService 单测：签发 / 解析 / 过期 / 篡改 / 错误密钥（不依赖数据库与 Spring 容器）。
 */
class JwtServiceTest {

    private static final String SECRET = "test-secret-0123456789-0123456789-abcdef";
    private static final String OTHER_SECRET = "other-secret-0123456789-0123456789-abcdef";

    private final JwtService jwtService = new JwtService(SECRET, 2);

    @Test
    void createToken_thenParse_returnsUidAndRole() {
        Instant before = Instant.now();
        IssuedToken issued = jwtService.createToken(42L, "SEEKER");
        Instant after = Instant.now();

        assertThat(issued.token()).isNotBlank();
        assertThat(issued.token().split("\\.")).hasSize(3);
        assertThat(issued.expiresAt())
                .isAfterOrEqualTo(before.plus(Duration.ofHours(2)))
                .isBeforeOrEqualTo(after.plus(Duration.ofHours(2)));

        AuthUser user = jwtService.parse(issued.token());
        assertThat(user.uid()).isEqualTo(42L);
        assertThat(user.role()).isEqualTo("SEEKER");
    }

    @Test
    void createToken_supportsLargeUidAndHrRole() {
        IssuedToken issued = jwtService.createToken(9_000_000_000L, "HR");
        AuthUser user = jwtService.parse(issued.token());
        assertThat(user.uid()).isEqualTo(9_000_000_000L);
        assertThat(user.role()).isEqualTo("HR");
    }

    @Test
    void parse_expiredToken_throwsUnauthenticated() {
        String expiredToken = Jwts.builder()
                .subject("7")
                .claim("uid", 7L)
                .claim("role", "SEEKER")
                .issuedAt(Date.from(Instant.now().minus(Duration.ofHours(2))))
                .expiration(Date.from(Instant.now().minus(Duration.ofSeconds(5))))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                .compact();

        assertThatThrownBy(() -> jwtService.parse(expiredToken))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode())
                        .isEqualTo(CommonErrorCode.UNAUTHENTICATED.code()));
    }

    @Test
    void parse_tamperedPayload_throwsUnauthenticated() {
        String token = jwtService.createToken(1L, "SEEKER").token();
        String[] parts = token.split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        // 把角色篡改为 ADMIN 后重新编码，签名不再匹配
        String tamperedPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.replace("SEEKER", "ADMIN ").getBytes(StandardCharsets.UTF_8));
        String tampered = parts[0] + "." + tamperedPayload + "." + parts[2];

        assertThatThrownBy(() -> jwtService.parse(tampered))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(20001));
    }

    @Test
    void parse_tokenSignedWithOtherSecret_throwsUnauthenticated() {
        String token = new JwtService(OTHER_SECRET, 2).createToken(1L, "SEEKER").token();
        assertThatThrownBy(() -> jwtService.parse(token))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(20001));
    }

    @Test
    void parse_blankOrGarbageToken_throwsUnauthenticated() {
        assertThatThrownBy(() -> jwtService.parse(null)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> jwtService.parse("  ")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> jwtService.parse("not-a-jwt")).isInstanceOf(BizException.class);
    }

    @Test
    void constructor_rejectsWeakSecretOrNonPositiveExpireHours() {
        assertThatThrownBy(() -> new JwtService("too-short", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtService(SECRET, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void createToken_withPermissions_roundTripsPermsClaim() {
        IssuedToken issued = jwtService.createToken(1L, "ADMIN",
                java.util.List.of("dashboard:view", "review:content"));
        AuthUser user = jwtService.parse(issued.token());

        assertThat(user.uid()).isEqualTo(1L);
        assertThat(user.role()).isEqualTo("ADMIN");
        assertThat(user.permissions()).containsExactly("dashboard:view", "review:content");
        assertThat(user.hasPermission("review:content")).isTrue();
        assertThat(user.hasPermission("system:manage")).isFalse();
    }

    @Test
    void createToken_withoutPermissions_leavesPermissionsNullAndUnrestricted() {
        AuthUser user = jwtService.parse(jwtService.createToken(2L, "ADMIN").token());

        assertThat(user.permissions()).isNull();
        assertThat(user.hasPermission("system:manage")).isTrue();
    }

    @Test
    void createToken_withWildcardPermission_allowsEveryPermission() {
        AuthUser user = jwtService.parse(jwtService.createToken(1L, "ADMIN", java.util.List.of("*")).token());

        assertThat(user.hasPermission("admin:manage")).isTrue();
        assertThat(user.hasPermission("anything:else")).isTrue();
    }

    @Test
    void createToken_withoutPermissions_equalsLegacyTwoArgAuthUser() {
        AuthUser user = jwtService.parse(jwtService.createToken(99L, "HR").token());
        assertThat(user).isEqualTo(new AuthUser(99L, "HR"));
    }
}
