package com.zhipinyuntu.job.service;

import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * WebhookUrlGuard 单测：内网 / 保留地址（IPv4 / IPv6 / IPv4-mapped）拒绝、公网地址放行、
 * allow-private-hosts 开发开关放行、非法 scheme / host / 端口拒绝、无法解析域名拒绝。
 */
class WebhookUrlGuardTest {

    private final WebhookUrlGuard strict = new WebhookUrlGuard(false);
    private final WebhookUrlGuard permissive = new WebhookUrlGuard(true);

    private static void assertRejected(WebhookUrlGuard guard, String url, String expectedMessagePart) {
        assertThatThrownBy(() -> guard.validate(url))
                .as("url %s", url)
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10002);
                    assertThat(ex.getMessage()).contains(expectedMessagePart);
                });
    }

    @Test
    void defaultConstructorFlag_isSecureByDefault() {
        assertThat(strict.isAllowPrivateHosts()).isFalse();
        assertThat(permissive.isAllowPrivateHosts()).isTrue();
    }

    @Test
    void rejectsLoopbackPrivateLinkLocalCgnatBenchmarkAndReservedIpv4() {
        List<String> blocked = List.of(
                "http://127.0.0.1/hook",
                "https://127.1.2.3:8443/hook",
                "http://localhost/hook",
                "http://localhost:8080/hook",
                "http://10.0.0.1/hook",
                "http://10.255.255.255/hook",
                "http://172.16.0.1/hook",
                "http://172.31.255.255/hook",
                "http://192.168.0.1/hook",
                "http://192.168.10.20:9000/hook",
                "http://169.254.169.254/latest/meta-data",
                "http://100.64.0.1/hook",
                "http://100.127.255.254/hook",
                "http://0.0.0.0/hook",
                "http://0.1.2.3/hook",
                "http://198.18.0.1/hook",
                "http://198.19.255.254/hook",
                "http://224.0.0.1/hook",
                "http://239.255.255.250/hook",
                "http://255.255.255.255/hook");
        for (String url : blocked) {
            assertRejected(strict, url, WebhookUrlGuard.MSG_PRIVATE_ADDRESS);
        }
    }

    @Test
    void rejectsLoopbackUlaAndIpv4MappedIpv6() {
        List<String> blocked = List.of(
                "http://[::1]/hook",
                "http://[::1]:8080/hook",
                "http://[::]/hook",
                "http://[fc00::1]/hook",
                "http://[fd12:3456:789a::1]/hook",
                "http://[fe80::1]/hook",
                "http://[ff02::1]/hook",
                "http://[::ffff:127.0.0.1]/hook",
                "http://[::ffff:10.0.0.1]/hook",
                "http://[::ffff:192.168.1.10]/hook",
                "http://[::ffff:169.254.169.254]/hook");
        for (String url : blocked) {
            assertRejected(strict, url, WebhookUrlGuard.MSG_PRIVATE_ADDRESS);
        }
    }

    @Test
    void allowsPublicIpAddresses() {
        assertThatCode(() -> strict.validate("http://93.184.216.34/hook")).doesNotThrowAnyException();
        assertThatCode(() -> strict.validate("https://8.8.8.8:8443/webhook")).doesNotThrowAnyException();
        assertThatCode(() -> strict.validate("https://1.1.1.1/hook?token=abc")).doesNotThrowAnyException();
        assertThatCode(() -> strict.validate("http://[2606:4700:4700::1111]/hook")).doesNotThrowAnyException();
    }

    @Test
    void allowPrivateHostsTrue_skipsPrivateRejectionButKeepsStructureValidation() {
        assertThatCode(() -> permissive.validate("http://127.0.0.1:18099/hook")).doesNotThrowAnyException();
        assertThatCode(() -> permissive.validate("http://localhost:18099/hook")).doesNotThrowAnyException();
        assertThatCode(() -> permissive.validate("http://10.0.0.8/hook")).doesNotThrowAnyException();
        assertThatCode(() -> permissive.validate("http://192.168.1.20/hook")).doesNotThrowAnyException();
        assertThatCode(() -> permissive.validate("http://[::1]/hook")).doesNotThrowAnyException();
        assertThatCode(() -> permissive.validate("https://hook.test/new")).doesNotThrowAnyException();

        assertRejected(permissive, "ftp://127.0.0.1/hook", WebhookUrlGuard.MSG_INVALID_SCHEME);
        assertRejected(permissive, "file:///etc/passwd", WebhookUrlGuard.MSG_INVALID_SCHEME);
        assertRejected(permissive, "javascript:alert(1)", WebhookUrlGuard.MSG_INVALID_SCHEME);
        assertRejected(permissive, "127.0.0.1:8080/hook", WebhookUrlGuard.MSG_INVALID_SCHEME);
        assertRejected(permissive, "http:///hook", WebhookUrlGuard.MSG_INVALID_HOST);
        assertRejected(permissive, "http://93.184.216.34:0/hook", WebhookUrlGuard.MSG_INVALID_PORT);
        assertRejected(permissive, "http://93.184.216.34:70000/hook", WebhookUrlGuard.MSG_INVALID_PORT);
    }

    @Test
    void rejectsInvalidSchemeAndMalformedUrls() {
        assertRejected(strict, "ftp://93.184.216.34/hook", WebhookUrlGuard.MSG_INVALID_SCHEME);
        assertRejected(strict, "file:///etc/passwd", WebhookUrlGuard.MSG_INVALID_SCHEME);
        assertRejected(strict, "gopher://127.0.0.1:6379/_INFO", WebhookUrlGuard.MSG_INVALID_SCHEME);
        assertRejected(strict, "hook.test/a", WebhookUrlGuard.MSG_INVALID_SCHEME);
        assertRejected(strict, "", WebhookUrlGuard.MSG_INVALID_SCHEME);
        assertRejected(strict, null, WebhookUrlGuard.MSG_INVALID_SCHEME);
        assertRejected(strict, "http://93.184.216.34:99999/hook", WebhookUrlGuard.MSG_INVALID_PORT);
        assertRejected(strict, "http://93.184.216.34:0/hook", WebhookUrlGuard.MSG_INVALID_PORT);
        assertRejected(strict, "http:///hook", WebhookUrlGuard.MSG_INVALID_HOST);
        assertRejected(strict, "http:// bad host/hook", WebhookUrlGuard.MSG_INVALID_URL);
    }

    @Test
    void rejectsUnresolvableHost() {
        assertRejected(strict, "http://zpy-nonexistent-webhook-host.invalid/hook",
                WebhookUrlGuard.MSG_UNRESOLVABLE);
    }

    @Test
    void isForbiddenAddress_classifiesReservedIpv4AndIpv6() throws Exception {
        assertThat(WebhookUrlGuard.isForbiddenAddress(null)).isTrue();
        assertThat(WebhookUrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("127.0.0.1"))).isTrue();
        assertThat(WebhookUrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("100.64.0.2"))).isTrue();
        assertThat(WebhookUrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("100.128.0.1"))).isFalse();
        assertThat(WebhookUrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("172.15.255.255"))).isFalse();
        assertThat(WebhookUrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("172.16.0.1"))).isTrue();
        assertThat(WebhookUrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("198.17.255.255"))).isFalse();
        assertThat(WebhookUrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("198.18.0.1"))).isTrue();
        assertThat(WebhookUrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("93.184.216.34"))).isFalse();
        assertThat(WebhookUrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("::1"))).isTrue();
        assertThat(WebhookUrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("fc00::1"))).isTrue();
        assertThat(WebhookUrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("fdff::1"))).isTrue();
        assertThat(WebhookUrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("2606:4700::1"))).isFalse();
    }
}
