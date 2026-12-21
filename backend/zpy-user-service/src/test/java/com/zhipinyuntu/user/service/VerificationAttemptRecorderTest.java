package com.zhipinyuntu.user.service;

import com.zhipinyuntu.user.repository.VerificationCodeRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

/**
 * VerificationAttemptRecorder 单测：失败尝试自增走独立事务（REQUIRES_NEW）提交，
 * 避免被外层注册 / 重置密码事务回滚撤销。
 */
@ExtendWith(MockitoExtension.class)
class VerificationAttemptRecorderTest {

    @Mock
    private VerificationCodeRepository repository;

    @Test
    void recordFailure_incrementsAttemptsOnRepository() {
        VerificationAttemptRecorder recorder = new VerificationAttemptRecorder(repository);

        recorder.recordFailure(7L);

        verify(repository).incrementAttempts(7L);
    }

    @Test
    void recordFailure_usesRequiresNewTransactionSoOuterRollbackKeepsCounter() throws Exception {
        Method method = VerificationAttemptRecorder.class.getMethod("recordFailure", long.class);

        Transactional tx = method.getAnnotation(Transactional.class);

        assertThat(tx).isNotNull();
        assertThat(tx.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
    }
}
