package com.zhipinyuntu.job.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * 渠道 Webhook 地址 SSRF 防护：创建 / 编辑渠道时校验目标地址，每次实际推送前再次校验（防 DNS rebinding）。
 *
 * <ul>
 *   <li>仅允许 {@code http://} / {@code https://}，host 非空、端口合法（1-65535）；</li>
 *   <li>解析域名全部 A/AAAA 记录，任一地址落在 loopback / anyLocal / linkLocal / siteLocal / multicast /
 *       CGNAT {@code 100.64.0.0/10} / {@code 0.0.0.0/8} / {@code 198.18.0.0/15} / IPv6 ULA {@code fc00::/7} /
 *       IPv4-mapped IPv6（解出 IPv4 再判）均拒绝；域名无法解析也拒绝；</li>
 *   <li>开发 / 本地测试放行开关 {@code zpy.channel.allow-private-hosts}（环境变量
 *       {@code CHANNEL_ALLOW_PRIVATE_HOSTS}，默认 false 安全）：为 true 时跳过 DNS 解析与私网地址拒绝，
 *       仅保留 scheme / host / 端口等结构校验，用于本地模拟接收端验收。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Component
public class WebhookUrlGuard {

    /** 目标解析到内网 / 保留地址。 */
    public static final String MSG_PRIVATE_ADDRESS = "Webhook 地址不允许指向内网或保留地址";
    /** 域名无法解析。 */
    public static final String MSG_UNRESOLVABLE = "Webhook 域名无法解析";
    /** scheme 非 http / https。 */
    public static final String MSG_INVALID_SCHEME = "Webhook 地址必须以 http:// 或 https:// 开头";
    /** URI 语法非法。 */
    public static final String MSG_INVALID_URL = "Webhook 地址格式非法";
    /** 缺少主机名。 */
    public static final String MSG_INVALID_HOST = "Webhook 地址缺少主机名";
    /** 端口非法。 */
    public static final String MSG_INVALID_PORT = "Webhook 地址端口非法";

    private final boolean allowPrivateHosts;

    public WebhookUrlGuard(@Value("${zpy.channel.allow-private-hosts:false}") boolean allowPrivateHosts) {
        this.allowPrivateHosts = allowPrivateHosts;
    }

    public boolean isAllowPrivateHosts() {
        return allowPrivateHosts;
    }

    /**
     * 校验 Webhook 地址；不合法时抛出 {@link BizException}（{@code CommonErrorCode.PARAM_INVALID}）。
     */
    public void validate(String url) {
        String value = url == null ? "" : url.trim();
        String lower = value.toLowerCase(Locale.ROOT);
        boolean looksHttp = (lower.startsWith("http://") && value.length() > "http://".length())
                || (lower.startsWith("https://") && value.length() > "https://".length());
        if (!looksHttp) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, MSG_INVALID_SCHEME);
        }
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, MSG_INVALID_URL);
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, MSG_INVALID_SCHEME);
        }
        scheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, MSG_INVALID_SCHEME);
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, MSG_INVALID_HOST);
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (host.isBlank()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, MSG_INVALID_HOST);
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, MSG_INVALID_PORT);
        }
        if (allowPrivateHosts) {
            return;
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, MSG_UNRESOLVABLE);
        }
        if (addresses == null || addresses.length == 0) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, MSG_UNRESOLVABLE);
        }
        for (InetAddress address : addresses) {
            if (isForbiddenAddress(address)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, MSG_PRIVATE_ADDRESS);
            }
        }
    }

    /**
     * 判断解析出的地址是否属于禁止访问的内网 / 保留地址。
     */
    static boolean isForbiddenAddress(InetAddress address) {
        if (address == null) {
            return true;
        }
        if (address instanceof Inet4Address) {
            return isForbiddenIpv4(address.getAddress());
        }
        if (address instanceof Inet6Address) {
            byte[] bytes = address.getAddress();
            if (isIpv4Mapped(bytes)) {
                return isForbiddenIpv4(new byte[]{bytes[12], bytes[13], bytes[14], bytes[15]});
            }
            if (address.isLoopbackAddress() || address.isAnyLocalAddress() || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress() || address.isMulticastAddress()) {
                return true;
            }
            // IPv6 ULA fc00::/7
            return (bytes[0] & 0xFE) == 0xFC;
        }
        return true;
    }

    private static boolean isIpv4Mapped(byte[] bytes) {
        if (bytes.length != 16) {
            return false;
        }
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return bytes[10] == (byte) 0xFF && bytes[11] == (byte) 0xFF;
    }

    private static boolean isForbiddenIpv4(byte[] bytes) {
        if (bytes == null || bytes.length != 4) {
            return true;
        }
        int b0 = bytes[0] & 0xFF;
        int b1 = bytes[1] & 0xFF;
        // 0.0.0.0/8
        if (b0 == 0) {
            return true;
        }
        // 10.0.0.0/8
        if (b0 == 10) {
            return true;
        }
        // 100.64.0.0/10（CGNAT）
        if (b0 == 100 && (b1 & 0xC0) == 64) {
            return true;
        }
        // 127.0.0.0/8（loopback）
        if (b0 == 127) {
            return true;
        }
        // 169.254.0.0/16（link-local / 云元数据）
        if (b0 == 169 && b1 == 254) {
            return true;
        }
        // 172.16.0.0/12
        if (b0 == 172 && (b1 & 0xF0) == 16) {
            return true;
        }
        // 192.168.0.0/16
        if (b0 == 192 && b1 == 168) {
            return true;
        }
        // 198.18.0.0/15（benchmarking）
        if (b0 == 198 && (b1 & 0xFE) == 18) {
            return true;
        }
        // 224.0.0.0/4 组播 + 240.0.0.0/4 保留 + 255.255.255.255 广播
        return b0 >= 224;
    }
}
