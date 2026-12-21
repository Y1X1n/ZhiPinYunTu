package com.zhipinyuntu.notify.service;

import com.zhipinyuntu.notify.client.UserContactClient;
import com.zhipinyuntu.notify.domain.NotificationCategory;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 通知外部通道分发（NTF-03/04/05，M8_CONTRACTS §3.3）：站内信写入成功后 best-effort 发送邮件 / 短信。
 *
 * <ul>
 *   <li>邮件：mail host 配置 且 分类不在 exclude-categories 且 email 非空 → SMTP 发送；</li>
 *   <li>短信：sms enabled 且 webhook-url 配置 且 phone 非空 → Webhook 发送；</li>
 *   <li>两通道均未配置时不查询联系方式；任何异常均捕获记日志，不向外抛出；</li>
 *   <li>消费线程调用 {@link #dispatchAsync}：提交到有界线程池（2 线程 / 队列 200，满队列仅记日志丢弃），
 *       不阻塞 Kafka 消费线程；{@link #dispatch} 为同步实现，保留供单测与内部使用；</li>
 *   <li>日志仅记录 userId / type / channel / 成功与否，不打印明文邮箱、手机号；
 *       失败日志只记异常类名（{@code ex.getClass().getSimpleName()}），不输出可能带收件人地址的异常消息。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Component
public class NotificationChannelDispatcher {

    private static final Logger log = LoggerFactory.getLogger(NotificationChannelDispatcher.class);

    /** 邮件主题前缀。 */
    public static final String MAIL_SUBJECT_PREFIX = "[智聘云图] ";
    /** 邮件正文落款。 */
    public static final String MAIL_SIGNATURE = "——智聘云图（本邮件由系统自动发送，请勿直接回复）";

    /** 异步分发线程数（核心 = 最大）。 */
    static final int ASYNC_POOL_SIZE = 2;
    /** 异步分发队列容量。 */
    static final int ASYNC_QUEUE_CAPACITY = 200;

    private final NotificationMailSender mailSender;
    private final NotificationSmsSender smsSender;
    private final UserContactClient userContactClient;
    private final Executor dispatchExecutor;

    @Autowired
    public NotificationChannelDispatcher(NotificationMailSender mailSender,
                                         NotificationSmsSender smsSender,
                                         UserContactClient userContactClient) {
        this(mailSender, smsSender, userContactClient, newDispatchExecutor());
    }

    /**
     * 测试可见构造器：注入自定义 Executor（如同一线程池 / 同步 Executor）。
     */
    NotificationChannelDispatcher(NotificationMailSender mailSender,
                                  NotificationSmsSender smsSender,
                                  UserContactClient userContactClient,
                                  Executor dispatchExecutor) {
        this.mailSender = mailSender;
        this.smsSender = smsSender;
        this.userContactClient = userContactClient;
        this.dispatchExecutor = dispatchExecutor;
    }

    private static ExecutorService newDispatchExecutor() {
        AtomicInteger sequence = new AtomicInteger();
        return new ThreadPoolExecutor(
                ASYNC_POOL_SIZE, ASYNC_POOL_SIZE, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(ASYNC_QUEUE_CAPACITY),
                runnable -> {
                    Thread thread = new Thread(runnable, "notify-channel-dispatch-" + sequence.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                },
                (runnable, pool) -> log.warn("通知通道异步分发队列已满，丢弃任务: active={} queued={}",
                        pool.getActiveCount(), pool.getQueue().size()));
    }

    /**
     * 优雅关闭异步分发线程池（等待在途任务最多 5s，超时强制中断）。
     */
    @PreDestroy
    void shutdown() {
        if (dispatchExecutor instanceof ExecutorService service) {
            service.shutdown();
            try {
                if (!service.awaitTermination(5, TimeUnit.SECONDS)) {
                    service.shutdownNow();
                }
            } catch (InterruptedException ex) {
                service.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 异步分发邮件 / 短信（best-effort：提交到有界线程池，队列满 / 已关闭时仅记日志丢弃，不向外抛出）。
     *
     * @param userId  接收用户 id
     * @param type    通知类型（用于分类与日志）
     * @param title   标题
     * @param content 内容（可为 null）
     */
    public void dispatchAsync(long userId, String type, String title, String content) {
        try {
            dispatchExecutor.execute(() -> {
                try {
                    dispatch(userId, type, title, content);
                } catch (Exception ex) {
                    log.warn("通知通道异步分发异常（已忽略）: userId={} type={} error={}",
                            userId, type, ex.getClass().getSimpleName());
                }
            });
        } catch (Exception ex) {
            log.warn("提交通知通道异步分发任务失败（已丢弃）: userId={} type={} error={}",
                    userId, type, ex.getClass().getSimpleName());
        }
    }

    /**
     * 站内信写入成功后分发邮件 / 短信（best-effort：内部捕获全部异常，不抛出）。
     *
     * @param userId  接收用户 id
     * @param type    通知类型（用于分类与日志）
     * @param title   标题
     * @param content 内容（可为 null）
     */
    public void dispatch(long userId, String type, String title, String content) {
        try {
            NotificationCategory category = NotificationCategory.classify(type);
            boolean mailWanted = mailSender.isConfigured() && !mailSender.isExcluded(category);
            boolean smsWanted = smsSender.isConfigured();
            if (!mailWanted && !smsWanted) {
                log.debug("邮件/短信通道未启用或分类已排除，跳过分发: userId={} type={} category={}",
                        userId, type, category);
                return;
            }
            Optional<UserContactClient.UserContact> contactOpt = userContactClient.findContact(userId);
            if (contactOpt.isEmpty()) {
                log.info("未获取到用户联系方式，跳过邮件/短信分发: userId={} type={} category={}",
                        userId, type, category);
                return;
            }
            UserContactClient.UserContact contact = contactOpt.get();
            String safeTitle = title == null ? "" : title;
            String safeContent = content == null ? "" : content;

            if (mailWanted) {
                String email = trimToNull(contact.email());
                if (email == null) {
                    log.debug("用户邮箱为空，跳过邮件分发: userId={} type={}", userId, type);
                } else {
                    try {
                        mailSender.send(email, MAIL_SUBJECT_PREFIX + safeTitle,
                                buildMailText(contact.nickname(), safeContent));
                        log.info("邮件通知发送成功: userId={} type={} channel=EMAIL to={}",
                                userId, type, maskEmail(email));
                    } catch (Exception ex) {
                        log.warn("邮件通知发送失败: userId={} type={} channel=EMAIL to={} error={}",
                                userId, type, maskEmail(email), ex.getClass().getSimpleName());
                    }
                }
            }

            if (smsWanted) {
                String phone = trimToNull(contact.phone());
                if (phone == null) {
                    log.debug("用户手机号为空，跳过短信分发: userId={} type={}", userId, type);
                } else {
                    try {
                        smsSender.send(phone, safeTitle, safeContent);
                        log.info("短信通知发送成功: userId={} type={} channel=SMS to={}",
                                userId, type, maskPhone(phone));
                    } catch (Exception ex) {
                        log.warn("短信通知发送失败: userId={} type={} channel=SMS to={} error={}",
                                userId, type, maskPhone(phone), ex.getClass().getSimpleName());
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("通知通道分发异常（已忽略）: userId={} type={} error={}",
                    userId, type, ex.getClass().getSimpleName());
        }
    }

    /**
     * 邮件正文模板：{@code {nickname}，您好：\n\n{content}\n\n——智聘云图（本邮件由系统自动发送，请勿直接回复）}。
     * 昵称为空时以「用户」称呼。
     */
    static String buildMailText(String nickname, String content) {
        String name = nickname == null || nickname.isBlank() ? "用户" : nickname.trim();
        String body = content == null ? "" : content;
        return name + "，您好：\n\n" + body + "\n\n" + MAIL_SIGNATURE;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** 邮箱脱敏：保留本地部分前 2 位与域名，如 {@code ab***@example.com}。 */
    static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "";
        }
        int at = email.indexOf('@');
        if (at <= 0) {
            return "***";
        }
        String local = email.substring(0, at);
        String prefix = local.substring(0, Math.min(2, local.length()));
        return prefix + "***" + email.substring(at);
    }

    /** 手机号脱敏：保留前 3 后 4，如 {@code 139****5678}。 */
    static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return "";
        }
        String trimmed = phone.trim();
        if (trimmed.length() <= 4) {
            return "****";
        }
        if (trimmed.length() <= 7) {
            return trimmed.charAt(0) + "****" + trimmed.charAt(trimmed.length() - 1);
        }
        return trimmed.substring(0, 3) + "****" + trimmed.substring(trimmed.length() - 4);
    }
}
