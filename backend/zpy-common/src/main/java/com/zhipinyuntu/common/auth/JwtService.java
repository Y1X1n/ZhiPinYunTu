package com.zhipinyuntu.common.auth;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

/**
 * JWT 签发与解析（HS256）。
 *
 * <p>纯 Java 实现，不依赖 Servlet / WebFlux：业务服务通过 {@code ZpyCommonAutoConfiguration} 自动装配，
 * 网关（WebFlux）在自身配置类中手工创建。</p>
 *
 * <p>Token 结构（ACC-02）：{@code sub = uid}、claims {@code uid(long)}、{@code role(String)}，
 * 默认有效期 {@code zpy.jwt.expire-hours} 小时。解析失败（签名不符 / 篡改 / 过期 / 格式错误）
 * 一律抛出 {@link BizException}（错误码 20001 UNAUTHENTICATED）。</p>
 *
 * @author zhipinyuntu
 */
public class JwtService {

    /** HS256 要求密钥不少于 32 字节。 */
    private static final int MIN_SECRET_BYTES = 32;
    private static final String CLAIM_UID = "uid";
    private static final String CLAIM_ROLE = "role";

    private final SecretKey key;
    private final long expireHours;

    /**
     * @param secret      HS256 密钥（UTF-8 编码后不少于 32 字节）
     * @param expireHours Token 有效期（小时，&gt; 0）
     */
    public JwtService(String secret, long expireHours) {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException("zpy.jwt.secret 长度必须不少于 " + MIN_SECRET_BYTES + " 字节（HS256 要求）");
        }
        if (expireHours <= 0) {
            throw new IllegalArgumentException("zpy.jwt.expire-hours 必须大于 0");
        }
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expireHours = expireHours;
    }

    public long expireHours() {
        return expireHours;
    }

    /**
     * 签发 Token。
     *
     * @param uid  用户 id
     * @param role 角色（SEEKER / HR / ADMIN）
     * @return Token 与过期时间
     */
    public IssuedToken createToken(long uid, String role) {
        if (role == null || role.isBlank()) {
            throw new IllegalArgumentException("role 不能为空");
        }
        Instant now = Instant.now();
        Instant expiresAt = now.plus(expireHours, ChronoUnit.HOURS);
        String token = Jwts.builder()
                .subject(Long.toString(uid))
                .claim(CLAIM_UID, uid)
                .claim(CLAIM_ROLE, role)
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiresAt))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
        return new IssuedToken(token, expiresAt);
    }

    /**
     * 解析并校验 Token。
     *
     * @param token JWT 字符串（不含 Bearer 前缀）
     * @return 已认证用户（uid, role）
     * @throws BizException 20001 UNAUTHENTICATED：Token 缺失 / 无效 / 被篡改 / 已过期
     */
    public AuthUser parse(String token) {
        if (token == null || token.isBlank()) {
            throw new BizException(CommonErrorCode.UNAUTHENTICATED);
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            String subject = claims.getSubject();
            if (subject == null || subject.isBlank()) {
                throw new BizException(CommonErrorCode.UNAUTHENTICATED);
            }
            long uid = Long.parseLong(subject);
            String role = claims.get(CLAIM_ROLE, String.class);
            if (role == null || role.isBlank()) {
                throw new BizException(CommonErrorCode.UNAUTHENTICATED);
            }
            return new AuthUser(uid, role);
        } catch (ExpiredJwtException ex) {
            throw new BizException(CommonErrorCode.UNAUTHENTICATED, "登录已过期，请重新登录");
        } catch (BizException ex) {
            throw ex;
        } catch (JwtException | IllegalArgumentException ex) {
            throw new BizException(CommonErrorCode.UNAUTHENTICATED);
        }
    }
}
