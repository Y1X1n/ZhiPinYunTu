package com.zhipinyuntu.common.autoconfigure;

import com.zhipinyuntu.common.storage.S3Properties;
import com.zhipinyuntu.common.storage.S3StorageClient;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 对象存储（S3）自动装配（M1_CONTRACTS §1.2）。
 *
 * <p>生效条件：classpath 存在 {@code io.minio.MinioClient}（common 中 minio 依赖为 optional，
 * 仅 company/resume 等服务显式引入）且配置了 {@code zpy.s3.endpoint}。
 * 不引入 minio 的服务（user/job/application/notify/gateway 等）不满足条件，不会加载任何 S3 相关类。</p>
 *
 * @author zhipinyuntu
 */
@AutoConfiguration
@ConditionalOnClass(name = "io.minio.MinioClient")
@ConditionalOnProperty(prefix = "zpy.s3", name = "endpoint")
@EnableConfigurationProperties(S3Properties.class)
public class S3AutoConfiguration {

    /**
     * S3 客户端：构造时自动确保 bucket 存在。
     */
    @Bean
    @ConditionalOnMissingBean
    public S3StorageClient s3StorageClient(S3Properties properties) {
        return new S3StorageClient(properties);
    }
}
