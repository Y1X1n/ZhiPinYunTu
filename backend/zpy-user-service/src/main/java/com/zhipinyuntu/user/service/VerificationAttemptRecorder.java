package com.zhipinyuntu.user.service;

import com.zhipinyuntu.user.repository.VerificationCodeRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 验证码错误尝试记录器：以独立事务（{@code REQUIRES_NEW}）提交 attempts 自增。
 *
 * <p>调用方（注册 / 重置密码）通常处于 {@code @Transactional} 中，校验失败抛 {@code BizException} 会回滚
 * 外层事务；若 attempts 自增发生在同一事务内会被一并撤销，导致「错 5 次失效」不生效。
 * 因此将自增放进独立 Bean 的独立事务并立即提交，下次校验可读到最新 attempts。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class VerificationAttemptRecorder {

    private final VerificationCodeRepository repository;

    public VerificationAttemptRecorder(VerificationCodeRepository repository) {
        this.repository = repository;
    }

    /**
     * 记录一次验证码校验失败（attempts + 1），在独立事务中提交，不受外层事务回滚影响。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(long codeId) {
        repository.incrementAttempts(codeId);
    }
}
