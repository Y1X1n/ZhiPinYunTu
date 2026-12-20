package com.zhipinyuntu.application.repository;

import com.zhipinyuntu.application.domain.InterviewSession;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * 面试会话文档访问（MongoDB 集合 {@code interview_sessions}，{@code _id} = string 形式的 inviteId；
 * M2_CONTRACTS §1.2）。
 *
 * @author zhipinyuntu
 */
@Repository
public class InterviewSessionRepository {

    private final MongoTemplate mongoTemplate;

    public InterviewSessionRepository(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    /**
     * 按 string 形式的 inviteId 查询会话文档。
     */
    public Optional<InterviewSession> findByInviteId(long inviteId) {
        return Optional.ofNullable(mongoTemplate.findById(String.valueOf(inviteId), InterviewSession.class));
    }

    /**
     * 保存会话文档（按 _id 覆盖 / 不存在则插入）。
     */
    public InterviewSession save(InterviewSession session) {
        return mongoTemplate.save(session);
    }
}
