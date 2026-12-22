package com.zhipinyuntu.talent.inventory.core.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public record InventoryRefData(List<OrgInfo> orgs, List<PositionInfo> positions, List<LevelInfo> levels) {

    public InventoryRefData {
        orgs = orgs == null ? List.of() : List.copyOf(orgs);
        positions = positions == null ? List.of() : List.copyOf(positions);
        levels = levels == null ? List.of() : List.copyOf(levels);
    }

    public Map<String, OrgInfo> orgByCode() {
        Map<String, OrgInfo> m = new LinkedHashMap<>();
        for (OrgInfo o : orgs) {
            m.put(o.orgCode(), o);
        }
        return m;
    }

    public Map<String, PositionInfo> positionByCode() {
        Map<String, PositionInfo> m = new LinkedHashMap<>();
        for (PositionInfo p : positions) {
            m.put(p.positionCode(), p);
        }
        return m;
    }

    public Set<String> validLevelCodes(String jobFamily) {
        return levels.stream()
                .filter(l -> l.jobFamily().equals(jobFamily) || "*".equals(l.jobFamily()))
                .map(LevelInfo::levelCode)
                .collect(Collectors.toSet());
    }
}
