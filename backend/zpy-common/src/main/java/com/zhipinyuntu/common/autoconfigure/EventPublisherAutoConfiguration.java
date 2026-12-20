package com.zhipinyuntu.common.autoconfigure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.mq.EventPublisher;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Kafka 事件发布器自动装配（M1_CONTRACTS §1.3）。
 *
 * <p>生效条件：classpath 存在 {@code org.springframework.kafka.core.KafkaTemplate}
 * （common 中 spring-kafka 依赖为 optional）且容器中已装配 {@code KafkaTemplate} bean
 * （Spring Boot {@code KafkaAutoConfiguration} 在检测到 spring-kafka 时自动装配）。
 * 未引入 spring-kafka 的服务（user/notify 等消费端不强制）不会加载本配置。</p>
 *
 * @author zhipinyuntu
 */
@AutoConfiguration
@AutoConfigureAfter(name = "org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration")
@ConditionalOnClass(name = "org.springframework.kafka.core.KafkaTemplate")
public class EventPublisherAutoConfiguration {

    @Bean
    @ConditionalOnBean(KafkaTemplate.class)
    @ConditionalOnMissingBean
    public EventPublisher eventPublisher(KafkaTemplate<String, String> kafkaTemplate, ObjectMapper objectMapper) {
        return new EventPublisher(kafkaTemplate, objectMapper);
    }
}
