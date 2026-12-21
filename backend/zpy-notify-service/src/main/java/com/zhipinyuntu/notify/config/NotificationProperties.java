package com.zhipinyuntu.notify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 通知服务通道配置（前缀 {@code zpy.notify}，M8_CONTRACTS §3.3）。
 *
 * <p>邮件：{@code host} 非空即启用；{@code exclude-categories} 默认 {@code MESSAGE}（不对聊天消息发邮件）。<br>
 * 短信：{@code enabled=true} 且 {@code webhook-url} 非空才启用；缺省均不启用，不影响服务启动。</p>
 *
 * @author zhipinyuntu
 */
@ConfigurationProperties(prefix = "zpy.notify")
public class NotificationProperties {

    private final Mail mail = new Mail();
    private final Sms sms = new Sms();

    public Mail getMail() {
        return mail;
    }

    public Sms getSms() {
        return sms;
    }

    /**
     * 邮件通道配置（{@code zpy.notify.mail}）。
     */
    public static class Mail {

        /** SMTP 主机；为空表示未配置（不启用邮件通道）。 */
        private String host = "";

        /** SMTP 端口（默认 1025，本地模拟接收端）。 */
        private int port = 1025;

        /** SMTP 用户名。 */
        private String username = "";

        /** SMTP 密码。 */
        private String password = "";

        /** 发件人地址。 */
        private String from = "noreply@zhipinyuntu.local";

        /** 是否启用 SMTP 认证（mail.smtp.auth）。 */
        private boolean auth = false;

        /** 是否启用 STARTTLS（mail.smtp.starttls.enable）。 */
        private boolean starttls = false;

        /** 是否启用 SSL（mail.smtp.ssl.enable）。 */
        private boolean ssl = false;

        /** 不发送邮件的通知分类（默认 MESSAGE）。 */
        private List<String> excludeCategories = new ArrayList<>(List.of("MESSAGE"));

        public String getHost() {
            return host;
        }

        public void setHost(String host) {
            this.host = host;
        }

        public int getPort() {
            return port;
        }

        public void setPort(int port) {
            this.port = port;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public String getFrom() {
            return from;
        }

        public void setFrom(String from) {
            this.from = from;
        }

        public boolean isAuth() {
            return auth;
        }

        public void setAuth(boolean auth) {
            this.auth = auth;
        }

        public boolean isStarttls() {
            return starttls;
        }

        public void setStarttls(boolean starttls) {
            this.starttls = starttls;
        }

        public boolean isSsl() {
            return ssl;
        }

        public void setSsl(boolean ssl) {
            this.ssl = ssl;
        }

        public List<String> getExcludeCategories() {
            return excludeCategories;
        }

        public void setExcludeCategories(List<String> excludeCategories) {
            this.excludeCategories = excludeCategories;
        }
    }

    /**
     * 短信通道配置（{@code zpy.notify.sms}）。
     */
    public static class Sms {

        /** 是否启用短信通道（默认 false）。 */
        private boolean enabled = false;

        /** 短信网关 Webhook 地址；为空表示未配置。 */
        private String webhookUrl = "";

        /** Webhook 鉴权 Token（为空则不带 Authorization 头）。 */
        private String webhookToken = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getWebhookUrl() {
            return webhookUrl;
        }

        public void setWebhookUrl(String webhookUrl) {
            this.webhookUrl = webhookUrl;
        }

        public String getWebhookToken() {
            return webhookToken;
        }

        public void setWebhookToken(String webhookToken) {
            this.webhookToken = webhookToken;
        }
    }
}
