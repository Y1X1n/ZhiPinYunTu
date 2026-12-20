package com.zhipinyuntu.user.config;

import com.zhipinyuntu.common.auth.PasswordHasher;
import com.zhipinyuntu.user.domain.UserRole;
import com.zhipinyuntu.user.domain.UserStatus;
import com.zhipinyuntu.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 初始化平台管理员账号：仅当库中不存在 {@code role = ADMIN} 的用户时创建。
 *
 * <p>手机号 / 密码通过环境变量注入（默认 {@code ADMIN_PHONE=13800000000}、{@code ADMIN_PASSWORD=Admin@123456}），
 * 日志只打印脱敏手机号与创建提示，<b>不打印密码</b>。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class AdminUserInitializer implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminUserInitializer.class);

    static final String ADMIN_NICKNAME = "平台管理员";

    private final UserRepository userRepository;
    private final PasswordHasher passwordHasher;
    private final String adminPhone;
    private final String adminPassword;

    public AdminUserInitializer(UserRepository userRepository,
                                PasswordHasher passwordHasher,
                                @Value("${ADMIN_PHONE:13800000000}") String adminPhone,
                                @Value("${ADMIN_PASSWORD:Admin@123456}") String adminPassword) {
        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
        this.adminPhone = adminPhone;
        this.adminPassword = adminPassword;
    }

    @Override
    @Transactional
    public void run(String... args) {
        if (userRepository.existsByRole(UserRole.ADMIN.name())) {
            return;
        }
        String phone = adminPhone == null ? "" : adminPhone.trim();
        if (phone.isEmpty()) {
            log.warn("初始化管理员跳过：ADMIN_PHONE 为空");
            return;
        }
        if (userRepository.existsByPhone(phone)) {
            log.warn("初始化管理员跳过：手机号 {} 已被非管理员账号占用，请通过环境变量 ADMIN_PHONE 指定其他手机号",
                    maskPhone(phone));
            return;
        }
        try {
            long id = userRepository.insert(phone, passwordHasher.hash(adminPassword), ADMIN_NICKNAME, null,
                    UserRole.ADMIN.name(), UserStatus.ACTIVE.name());
            log.info("已初始化平台管理员账号：id={}，手机号={}（初始密码取自环境变量 ADMIN_PASSWORD，请首次登录后修改）",
                    id, maskPhone(phone));
        } catch (DuplicateKeyException ex) {
            log.warn("初始化管理员跳过：手机号 {} 已存在", maskPhone(phone));
        }
    }

    /**
     * 手机号脱敏：保留前 3 位与后 4 位（日志不落明文手机号，DEV_STANDARDS §8）。
     */
    static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return "****";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
