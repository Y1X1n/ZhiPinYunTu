package com.zhipinyuntu.talent.orgmember;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.result.PageResult;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.auth.TalentPermissionCatalog;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class OrgDirectoryService {

    private final OrgMemberRepository repository;
    private final TalentAccessGuard guard;
    private final ObjectMapper objectMapper;

    public OrgDirectoryService(OrgMemberRepository repository, TalentAccessGuard guard, ObjectMapper objectMapper) {
        this.repository = repository;
        this.guard = guard;
        this.objectMapper = objectMapper;
    }

    public List<Map<String, Object>> orgTree() {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_VIEW);
        if (!ctx.allCompanyScope() && ctx.orgIds().isEmpty()) {
            return List.of();
        }
        List<OrgMemberRepository.OrgRow> all = repository.findOrgs(ctx.companyId());
        if (all.isEmpty()) {
            return List.of();
        }
        Map<Long, OrgMemberRepository.OrgRow> byId = new HashMap<>();
        for (OrgMemberRepository.OrgRow org : all) {
            byId.put(org.id(), org);
        }

        Set<Long> includedIds = new HashSet<>();
        if (ctx.allCompanyScope()) {
            includedIds.addAll(byId.keySet());
        } else {
            for (Long orgId : ctx.orgIds()) {
                Long cursor = orgId;
                while (cursor != null && byId.containsKey(cursor) && includedIds.add(cursor)) {
                    cursor = byId.get(cursor).parentId();
                }
            }
        }

        Map<Long, Integer> directCounts = repository.countActiveEmployeesByOrg(ctx.companyId());
        List<OrgMemberRepository.OrgRow> included = all.stream()
                .filter(o -> includedIds.contains(o.id()))
                .sorted(Comparator.comparingInt(OrgMemberRepository.OrgRow::sortOrder)
                        .thenComparingLong(OrgMemberRepository.OrgRow::id))
                .toList();

        Map<Long, List<OrgMemberRepository.OrgRow>> childrenMap = new HashMap<>();
        List<OrgMemberRepository.OrgRow> roots = new ArrayList<>();
        for (OrgMemberRepository.OrgRow org : included) {
            Long parentId = org.parentId();
            if (parentId == null || !includedIds.contains(parentId)) {
                roots.add(org);
            } else {
                childrenMap.computeIfAbsent(parentId, k -> new ArrayList<>()).add(org);
            }
        }

        Set<Long> scopedEmployeeOrgs = ctx.allCompanyScope() ? byId.keySet() : new HashSet<>(ctx.orgIds());
        return buildNodes(roots, childrenMap, directCounts, scopedEmployeeOrgs);
    }

    private List<Map<String, Object>> buildNodes(List<OrgMemberRepository.OrgRow> nodes,
                                                 Map<Long, List<OrgMemberRepository.OrgRow>> childrenMap,
                                                 Map<Long, Integer> directCounts,
                                                 Set<Long> scopedEmployeeOrgs) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (OrgMemberRepository.OrgRow org : nodes) {
            List<Map<String, Object>> children = buildNodes(
                    childrenMap.getOrDefault(org.id(), List.of()), childrenMap, directCounts, scopedEmployeeOrgs);
            int count = scopedEmployeeOrgs.contains(org.id()) ? directCounts.getOrDefault(org.id(), 0) : 0;
            for (Map<String, Object> child : children) {
                count += ((Number) child.get("employeeCount")).intValue();
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", org.id());
            node.put("orgCode", org.orgCode());
            node.put("orgName", org.orgName());
            node.put("parentId", org.parentId());
            node.put("employeeCount", count);
            node.put("children", children);
            result.add(node);
        }
        return result;
    }

    public List<Map<String, Object>> positions(String jobFamily) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_VIEW);
        String family = jobFamily == null || jobFamily.isBlank() ? null : jobFamily.trim();
        return repository.findPositions(ctx.companyId(), family).stream().map(row -> {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("id", row.id());
            map.put("positionCode", row.positionCode());
            map.put("positionName", row.positionName());
            map.put("orgId", row.orgId());
            map.put("jobFamily", row.jobFamily());
            map.put("minLevel", row.minLevel());
            map.put("maxLevel", row.maxLevel());
            map.put("isKeyPosition", row.isKeyPosition());
            map.put("minSuccessors", row.minSuccessors());
            return map;
        }).toList();
    }

    public List<Map<String, Object>> jobLevels(String jobFamily) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.KB_VIEW);
        String family = jobFamily == null || jobFamily.isBlank() ? null : jobFamily.trim();
        return repository.findJobLevels(ctx.companyId(), family).stream().map(row -> {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("id", row.id());
            map.put("jobFamily", row.jobFamily());
            map.put("levelCode", row.levelCode());
            map.put("levelName", row.levelName());
            map.put("levelRank", row.levelRank());
            return map;
        }).toList();
    }

    public PageResult<Map<String, Object>> auditEvents(String action, String targetType, String targetId,
                                                       Integer page, Integer pageSize) {
        TalentContext ctx = guard.require(TalentPermissionCatalog.TALENT_AUDIT_VIEW);
        int p = PageResult.clampPage(page == null ? 1 : page);
        int size = PageResult.clampPageSize(pageSize == null ? 20 : pageSize, 20);
        long total = repository.countAuditEvents(ctx.companyId(), action, targetType, targetId);
        List<Map<String, Object>> items = total == 0 ? List.of()
                : repository.findAuditEvents(ctx.companyId(), action, targetType, targetId, (p - 1) * size, size)
                .stream().map(this::auditMap).toList();
        return PageResult.of(total, p, size, items);
    }

    private Map<String, Object> auditMap(OrgMemberRepository.AuditRow row) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", row.id());
        map.put("actorUserId", row.actorUserId());
        map.put("actorType", row.actorType());
        map.put("action", row.action());
        map.put("targetType", row.targetType());
        map.put("targetId", row.targetId());
        map.put("summary", row.summary());
        map.put("beforeAfter", parseJson(row.beforeAfterJson()));
        map.put("traceId", row.traceId());
        map.put("createdAt", row.createdAt());
        return map;
    }

    private Object parseJson(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception ex) {
            return null;
        }
    }
}
