package com.zhipinyuntu.talent.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.AuthUser;
import com.zhipinyuntu.common.auth.UserContext;
import com.zhipinyuntu.common.trace.TraceContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.Map;

@Service
public class TalentAuditService {

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public TalentAuditService(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    public void record(long companyId, String action, String targetType, String targetId, String summary) {
        AuthUser user = UserContext.get();
        Long actorId = user == null ? null : user.uid();
        String actorType = user == null ? "SYSTEM" : "USER";
        record(companyId, actorId, actorType, action, targetType, targetId, summary, null);
    }

    public void record(long companyId, Long actorUserId, String actorType, String action,
                       String targetType, String targetId, String summary, Map<String, Object> beforeAfter) {
        String beforeJson = null;
        if (beforeAfter != null && !beforeAfter.isEmpty()) {
            try {
                beforeJson = objectMapper.writeValueAsString(beforeAfter);
            } catch (Exception ex) {
                beforeJson = null;
            }
        }
        String trimmedSummary = summary == null ? "" : summary.substring(0, Math.min(summary.length(), 300));
        jdbcClient.sql("""
                        INSERT INTO talent_svc.talent_audit_events
                        (company_id, actor_user_id, actor_type, action, target_type, target_id, summary, before_after, trace_id)
                        VALUES (:companyId, :actorUserId, :actorType, :action, :targetType, :targetId, :summary, :beforeAfter::jsonb, :traceId)
                        """)
                .param("companyId", companyId)
                .param("actorUserId", actorUserId)
                .param("actorType", actorType == null ? "USER" : actorType)
                .param("action", action)
                .param("targetType", targetType)
                .param("targetId", targetId == null ? "" : targetId)
                .param("summary", trimmedSummary)
                .param("beforeAfter", beforeJson)
                .param("traceId", TraceContext.currentOrCreate())
                .update();
    }
}
