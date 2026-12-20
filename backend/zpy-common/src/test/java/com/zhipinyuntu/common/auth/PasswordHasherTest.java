package com.zhipinyuntu.common.auth;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PasswordHasher 单测：BCrypt 哈希与校验。
 */
class PasswordHasherTest {

    private final PasswordHasher hasher = new PasswordHasher();

    @Test
    void hash_producesSaltedBcryptDigest() {
        String first = hasher.hash("Admin@123456");
        String second = hasher.hash("Admin@123456");

        assertThat(first).startsWith("$2");
        assertThat(first).hasSize(60);
        assertThat(first).isNotEqualTo(second);
        assertThat(first).doesNotContain("Admin@123456");
    }

    @Test
    void matches_returnsTrueForCorrectPassword() {
        String hash = hasher.hash("Passw0rd!xyz");
        assertThat(hasher.matches("Passw0rd!xyz", hash)).isTrue();
    }

    @Test
    void matches_returnsFalseForWrongPasswordOrInvalidHash() {
        String hash = hasher.hash("Passw0rd!xyz");

        assertThat(hasher.matches("passw0rd!xyz", hash)).isFalse();
        assertThat(hasher.matches("", hash)).isFalse();
        assertThat(hasher.matches(null, hash)).isFalse();
        assertThat(hasher.matches("Passw0rd!xyz", null)).isFalse();
        assertThat(hasher.matches("Passw0rd!xyz", "not-a-bcrypt-hash")).isFalse();
        assertThat(hasher.matches("Passw0rd!xyz", "")).isFalse();
    }
}
