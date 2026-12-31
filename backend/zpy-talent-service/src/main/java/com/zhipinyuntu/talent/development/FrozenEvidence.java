package com.zhipinyuntu.talent.development;

import com.zhipinyuntu.talent.development.model.DevModels.PlanInfo;

import java.util.*;

/** Resolve only canonical typed IDs occurring exactly once in the plan's own snapshot. */
public final class FrozenEvidence {
    private final Map<String,String> labels = new LinkedHashMap<>();
    private final Map<String,String> measures = new LinkedHashMap<>();
    private final Set<String> seen = new HashSet<>();
    private static final Map<String,String> CATEGORIES = Map.of(
            "EVAL","正式评价","PROJECT","项目经历","WISH","本人意愿","COMPETENCY","岗位胜任标准");

    public static FrozenEvidence of(PlanInfo plan) {
        return new FrozenEvidence(DevJson.mapFromJsonOrEmpty(plan.evidenceSnapshotJson()), plan.employeeId());
    }

    private FrozenEvidence(Map<String,Object> snap, long employeeId) {
        if (!Long.toString(employeeId).equals(String.valueOf(snap.get("employeeId")))) return;
        Set<String> allowed = new HashSet<>(DevJson.stringList(snap.get("allowedRefIds")));
        Map<String,Object> names = DevJson.asMap(snap.get("evidenceLabels"));
        for (String type : CATEGORIES.keySet()) {
            String field = switch(type) {
                case "EVAL" -> "officialEvaluations";
                case "PROJECT" -> "projects";
                case "WISH" -> "wish";
                default -> "competencyRequirements";
            };
            String key = switch(type) {
                case "EVAL" -> "evalId";
                case "PROJECT" -> "projectId";
                case "WISH" -> "wishId";
                default -> "itemCode";
            };
            List<Object> entries = type.equals("WISH") ? Collections.singletonList(snap.get(field))
                    : DevJson.asList(snap.get(field));
            if (entries == null) continue;
            for (Object entry : entries) {
                var row = DevJson.asMap(entry);
                if (row == null || row.get(key) == null) continue;
                String raw = row.get(key).toString();
                String ref = type + ":" + raw;
                if (!seen.add(ref)) {
                    labels.remove(ref);
                    continue;
                }
                if (raw.isBlank() || (!type.equals("COMPETENCY") && !raw.matches("[1-9][0-9]*"))
                        || !ref.equals(row.get("refId")) || !allowed.contains(ref)) continue;
                if (row.containsKey("employeeId") && !Long.toString(employeeId).equals(String.valueOf(row.get("employeeId")))) continue;
                String label = names == null ? null : DevJson.str(names.get(ref));
                labels.put(ref,label == null ? CATEGORIES.get(type) : label);
            }
        }
        List<Object> items = DevJson.asList(snap.get("candidateMeasures"));
        if (items != null) for (Object item : items) {
            var row = DevJson.asMap(item);
            if (row == null) continue;
            String key = DevJson.str(row.get("measureId"));
            if (key != null) {
                if (seen.add("MEASURE:"+key)) measures.put(key,DevJson.strOrEmpty(row.get("title")));
                else measures.remove(key);
            }
        }
    }

    List<String> ids() { return List.copyOf(labels.keySet()); }
    String measure(String id) { return measures.get(id); }

    Map<String,Object> resolve(Map<String,Object> ref) {
        String id = DevJson.str(ref.get("id"));
        if (!labels.containsKey(id)) return null;
        String type = id.substring(0,id.indexOf(':'));
        if (ref.get("type") != null && !type.equals(ref.get("type"))) return null;
        return Map.of("id",id,"type",type,"label",labels.get(id));
    }

    public List<Map<String,Object>> project(Object refs, boolean manager) {
        List<Object> list = DevJson.asList(refs);
        List<Map<String,Object>> out = new ArrayList<>();
        if (list == null) return out;
        for (Object value : list) {
            var input = DevJson.asMap(value);
            var ref = input == null ? null : resolve(input);
            if (ref == null) out.add(Map.of("type","UNKNOWN","label","来源待核"));
            else if (manager) out.add(ref);
            else out.add(Map.of("type",ref.get("type"),"label",CATEGORIES.get(ref.get("type"))));
        }
        return out;
    }
}
