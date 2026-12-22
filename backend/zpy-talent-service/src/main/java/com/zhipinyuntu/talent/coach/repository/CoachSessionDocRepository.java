package com.zhipinyuntu.talent.coach.repository;

import com.zhipinyuntu.talent.coach.CoachConstants;
import com.zhipinyuntu.talent.coach.JsonSupport;
import org.bson.Document;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mongo 对练过程文档仓储（集合 talent_coach_session_docs）。
 *
 * <p>文档结构：{_id: String(sessionId), sessionId, companyId, interviewerUserId, turnCount, turns: [...],
 * clientTurnIds: [...], personaState: {unlockedFactKeys: [...], revealedFactKeys: [...]}}。</p>
 */
@Repository
public class CoachSessionDocRepository {

    private final MongoTemplate mongoTemplate;

    public CoachSessionDocRepository(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    public void ensureSessionDoc(long sessionId, long companyId, long interviewerUserId) {
        String now = OffsetDateTime.now().toString();
        Map<String, Object> personaState = new LinkedHashMap<>();
        personaState.put("unlockedFactKeys", new ArrayList<String>());
        personaState.put("revealedFactKeys", new ArrayList<String>());
        Update update = new Update()
                .setOnInsert("sessionId", sessionId)
                .setOnInsert("companyId", companyId)
                .setOnInsert("interviewerUserId", interviewerUserId)
                .setOnInsert("turnCount", 0)
                .setOnInsert("turns", new ArrayList<Map<String, Object>>())
                .setOnInsert("clientTurnIds", new ArrayList<String>())
                .setOnInsert("personaState", personaState)
                .setOnInsert("createdAt", now)
                .set("updatedAt", now);
        mongoTemplate.upsert(Query.query(Criteria.where("_id").is(String.valueOf(sessionId))),
                update, CoachConstants.MONGO_COLLECTION);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> findDoc(long sessionId) {
        Document doc = mongoTemplate.findOne(Query.query(Criteria.where("_id").is(String.valueOf(sessionId))),
                Document.class, CoachConstants.MONGO_COLLECTION);
        return doc == null ? null : new LinkedHashMap<>(doc);
    }

    public Map<String, Object> findOrInitDoc(long sessionId, long companyId, long interviewerUserId) {
        Map<String, Object> doc = findDoc(sessionId);
        if (doc == null) {
            ensureSessionDoc(sessionId, companyId, interviewerUserId);
            doc = findDoc(sessionId);
        }
        return doc;
    }

    /**
     * 原子 CAS 追加一轮 turn：仅当 Mongo 文档 turnCount == expectedTurnCount 且 clientTurnId 未写入时生效。
     * 单文档 findAndModify 原子执行，返回 false 表示并发冲突（Mongo 未写入）。
     */
    public boolean appendTurnCas(long sessionId, int expectedTurnCount, Map<String, Object> turn,
                                 List<String> unlockedFactKeys, List<String> revealedFactKeys) {
        Query query = Query.query(Criteria.where("_id").is(String.valueOf(sessionId))
                .and("turnCount").is(expectedTurnCount)
                .and("clientTurnIds").ne(turn.get("clientTurnId")));
        Update update = new Update()
                .push("turns", new Document(turn))
                .addToSet("clientTurnIds", turn.get("clientTurnId"))
                .set("turnCount", expectedTurnCount + 1)
                .set("personaState.unlockedFactKeys", new ArrayList<>(unlockedFactKeys))
                .set("personaState.revealedFactKeys", new ArrayList<>(revealedFactKeys))
                .set("updatedAt", OffsetDateTime.now().toString());
        Document updated = mongoTemplate.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), Document.class, CoachConstants.MONGO_COLLECTION);
        return updated != null;
    }

    // ------------------------------------------------------------------
    // 纯读取辅助
    // ------------------------------------------------------------------

    public static List<Map<String, Object>> turnsOf(Map<String, Object> doc) {
        if (doc == null) {
            return new ArrayList<>();
        }
        return JsonSupport.asListOfMaps(doc.get("turns"));
    }

    public static Set<String> unlockedFactKeysOf(Map<String, Object> doc) {
        Set<String> out = new LinkedHashSet<>();
        if (doc != null && doc.get("personaState") instanceof Map<?, ?> ps) {
            for (String s : JsonSupport.toStringList(ps.get("unlockedFactKeys"))) {
                out.add(s);
            }
        }
        return out;
    }

    public static Set<String> revealedFactKeysOf(Map<String, Object> doc) {
        Set<String> out = new LinkedHashSet<>();
        if (doc != null && doc.get("personaState") instanceof Map<?, ?> ps) {
            for (String s : JsonSupport.toStringList(ps.get("revealedFactKeys"))) {
                out.add(s);
            }
        }
        return out;
    }

    public static Map<String, Object> findTurnByClientTurnId(Map<String, Object> doc, String clientTurnId) {
        if (clientTurnId == null) {
            return null;
        }
        for (Map<String, Object> turn : turnsOf(doc)) {
            if (clientTurnId.equals(turn.get("clientTurnId"))) {
                return turn;
            }
        }
        return null;
    }

    public static Map<String, Object> findTurnByTurnNo(Map<String, Object> doc, int turnNo) {
        for (Map<String, Object> turn : turnsOf(doc)) {
            Integer no = JsonSupport.intOrNull(turn.get("turnNo"));
            if (no != null && no == turnNo) {
                return turn;
            }
        }
        return null;
    }
}
