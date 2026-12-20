package com.zhipinyuntu.job.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.job.dto.JobPublicDetailResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * 职位详情 Redis 缓存（M1_CONTRACTS §4 / DEV_STANDARDS §6.2）。
 *
 * <p>Key：{@code zpy:job:detail:{id}}，值为详情 JSON（String），TTL 120s；
 * 任何职位状态/字段变更时删除该 key。Redis 不可用时静默降级（记 warn 日志，直接走 DB）。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class JobCache {

    /** 详情缓存 Key 前缀。 */
    public static final String DETAIL_KEY_PREFIX = "zpy:job:detail:";
    /** 详情缓存 TTL（秒）。 */
    public static final long DETAIL_TTL_SECONDS = 120L;

    private static final Logger log = LoggerFactory.getLogger(JobCache.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public JobCache(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public static String detailKey(long jobId) {
        return DETAIL_KEY_PREFIX + jobId;
    }

    public Optional<JobPublicDetailResponse> get(long jobId) {
        try {
            String json = redisTemplate.opsForValue().get(detailKey(jobId));
            if (json == null || json.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(json, JobPublicDetailResponse.class));
        } catch (Exception ex) {
            log.warn("读取职位详情缓存失败 jobId={}: {}", jobId, ex.toString());
            return Optional.empty();
        }
    }

    public void put(long jobId, JobPublicDetailResponse detail) {
        try {
            redisTemplate.opsForValue().set(detailKey(jobId), objectMapper.writeValueAsString(detail),
                    Duration.ofSeconds(DETAIL_TTL_SECONDS));
        } catch (Exception ex) {
            log.warn("写入职位详情缓存失败 jobId={}: {}", jobId, ex.toString());
        }
    }

    public void evict(long jobId) {
        try {
            redisTemplate.delete(detailKey(jobId));
        } catch (Exception ex) {
            log.warn("删除职位详情缓存失败 jobId={}: {}", jobId, ex.toString());
        }
    }
}
