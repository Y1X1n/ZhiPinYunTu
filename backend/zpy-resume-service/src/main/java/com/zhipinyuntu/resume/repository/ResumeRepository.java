package com.zhipinyuntu.resume.repository;

import com.zhipinyuntu.resume.domain.ResumeDocument;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 简历文档访问（MongoDB 集合 {@code resumes}，M1_CONTRACTS §5）。
 *
 * @author zhipinyuntu
 */
@Repository
public class ResumeRepository {

    private final MongoTemplate mongoTemplate;

    public ResumeRepository(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    /**
     * 本人简历列表：默认简历排前（{@code isDefault} 降序），其次按创建时间升序。
     */
    public List<ResumeDocument> findByUserId(long userId) {
        Query query = new Query(Criteria.where("userId").is(userId))
                .with(Sort.by(Sort.Order.desc("isDefault"), Sort.Order.asc("createdAt"), Sort.Order.asc("_id")));
        return mongoTemplate.find(query, ResumeDocument.class);
    }

    public Optional<ResumeDocument> findById(String id) {
        return Optional.ofNullable(mongoTemplate.findById(id, ResumeDocument.class));
    }

    public long countByUserId(long userId) {
        return mongoTemplate.count(new Query(Criteria.where("userId").is(userId)), ResumeDocument.class);
    }

    /**
     * 本人最早创建的一份简历（删除默认简历后用于回补默认标记）。
     */
    public Optional<ResumeDocument> findEarliestByUserId(long userId) {
        Query query = new Query(Criteria.where("userId").is(userId))
                .with(Sort.by(Sort.Order.asc("createdAt"), Sort.Order.asc("_id")))
                .limit(1);
        return Optional.ofNullable(mongoTemplate.findOne(query, ResumeDocument.class));
    }

    public ResumeDocument save(ResumeDocument document) {
        return mongoTemplate.save(document);
    }

    public void deleteById(String id) {
        mongoTemplate.remove(new Query(Criteria.where("_id").is(id)), ResumeDocument.class);
    }
}
