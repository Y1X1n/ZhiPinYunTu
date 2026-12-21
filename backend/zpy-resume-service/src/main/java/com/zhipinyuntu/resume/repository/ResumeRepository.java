package com.zhipinyuntu.resume.repository;

import com.zhipinyuntu.resume.domain.ResumeDocument;
import com.zhipinyuntu.resume.domain.ResumeVisibility;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;

import java.util.Collection;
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

    /**
     * 按 id 集合批量查询简历（Mongo {@code _id in (...)} 一次取回，避免逐条 N+1）；空集合直接返回空列表。
     */
    public List<ResumeDocument> findByIds(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        Query query = new Query(Criteria.where("_id").in(ids));
        List<ResumeDocument> documents = mongoTemplate.find(query, ResumeDocument.class);
        return documents == null ? List.of() : documents;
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

    /**
     * 取消某用户全部简历的默认标记（M4_CONTRACTS §2：设默认前先全部置 false）。
     *
     * @return 被更新的文档数
     */
    public long clearDefaultFlag(long userId) {
        Query query = new Query(Criteria.where("userId").is(userId));
        Update update = new Update().set("isDefault", false);
        return mongoTemplate.updateMulti(query, update, ResumeDocument.class).getModifiedCount();
    }

    /**
     * 全部对 HR 人才搜索开放的简历（仅 {@code visibility == OPEN_TO_RECOMMEND}；历史文档缺省字段不算），
     * 按 {@code updatedAt} 降序（字符串序与 ISO-8601 同偏移一致，服务层再做精确时间排序与过滤分页）。
     */
    public List<ResumeDocument> findOpenToRecommend() {
        Query query = new Query(Criteria.where("visibility").is(ResumeVisibility.OPEN_TO_RECOMMEND.name()))
                .with(Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.asc("_id")));
        return mongoTemplate.find(query, ResumeDocument.class);
    }

    public ResumeDocument save(ResumeDocument document) {
        return mongoTemplate.save(document);
    }

    public void deleteById(String id) {
        mongoTemplate.remove(new Query(Criteria.where("_id").is(id)), ResumeDocument.class);
    }
}
