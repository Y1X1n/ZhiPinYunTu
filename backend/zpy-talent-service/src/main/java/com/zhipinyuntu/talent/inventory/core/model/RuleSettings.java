package com.zhipinyuntu.talent.inventory.core.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record RuleSettings(boolean enabled, String severity, Map<String, Object> params) {

    public RuleSettings {
        params = params == null ? Map.of() : Map.copyOf(params);
    }

    public static final List<String> CODES = List.of(
            "R01_REQUIRED_MISSING", "R02_DUPLICATE_KEY", "R03_TYPE_OR_ENUM_INVALID", "R04_ORPHAN_REFERENCE",
            "R05_REPORTED_HEADCOUNT_MISMATCH", "R06_TOTAL_HEADCOUNT_MISMATCH", "R07_RATIO_OUT_OF_RANGE",
            "R08_RATIO_SUM_OR_SELF_REPORT_MISMATCH", "R09_KEY_POSITION_SUCCESSOR_GAP",
            "R10_PIPELINE_STRUCTURE_GAP", "R11_LOGIC_CONFLICT", "R12_SCOPE_VIOLATION");

    public static Map<String, RuleSettings> defaults() {
        Map<String, RuleSettings> m = new LinkedHashMap<>();
        m.put("R01_REQUIRED_MISSING", new RuleSettings(true, "BLOCKER", Map.of("requiredRosterFields",
                List.of("employee_no", "org_code", "position_code", "job_level", "performance_rating", "potential_level"))));
        m.put("R02_DUPLICATE_KEY", new RuleSettings(true, "BLOCKER", Map.of()));
        m.put("R03_TYPE_OR_ENUM_INVALID", new RuleSettings(true, "BLOCKER", Map.of()));
        m.put("R04_ORPHAN_REFERENCE", new RuleSettings(true, "BLOCKER", Map.of()));
        m.put("R05_REPORTED_HEADCOUNT_MISMATCH", new RuleSettings(true, "BLOCKER", Map.of()));
        m.put("R06_TOTAL_HEADCOUNT_MISMATCH", new RuleSettings(true, "WARNING", Map.of()));
        m.put("R07_RATIO_OUT_OF_RANGE", new RuleSettings(true, "WARNING",
                Map.of("highPotentialMaxPct", 20.0, "perfAboveAMaxPct", 30.0, "highPotentialMinPct", 0.0,
                        "perfAboveAMinPct", 0.0, "lowPerfMaxPct", 100.0, "levelMaxPct", 100.0)));
        m.put("R08_RATIO_SUM_OR_SELF_REPORT_MISMATCH", new RuleSettings(true, "WARNING", Map.of("ratioTolerancePct", 0.1, "sumTolerancePct", 0.1)));
        m.put("R09_KEY_POSITION_SUCCESSOR_GAP", new RuleSettings(true, "WARNING",
                Map.of("minSuccessorsPerKeyPosition", 2, "minReadyNowPerKeyPosition", 0)));
        m.put("R10_PIPELINE_STRUCTURE_GAP", new RuleSettings(true, "WARNING",
                Map.of("inversionMaxRatio", 2.0, "minAdjacentLevelRatio", 0.3)));
        m.put("R11_LOGIC_CONFLICT", new RuleSettings(true, "WARNING",
                Map.of("minReadyNowTenureMonths", 12, "maxConcurrentNominations", 3)));
        m.put("R12_SCOPE_VIOLATION", new RuleSettings(true, "BLOCKER", Map.of()));
        return m;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, RuleSettings> fromConfigJson(Map<String, Object> configJson) {
        Map<String, RuleSettings> base = new LinkedHashMap<>(defaults());
        if (configJson == null || configJson.isEmpty()) {
            return base;
        }
        Map<String, Object> src = new LinkedHashMap<>(configJson);
        Object nested = src.get("inventory");
        if (nested instanceof Map<?, ?> nm) {
            for (Map.Entry<?, ?> e : nm.entrySet()) {
                src.put(String.valueOf(e.getKey()), e.getValue());
            }
        }
        for (String code : CODES) {
            Object raw = src.get(code);
            if (!(raw instanceof Map<?, ?> rm)) {
                continue;
            }
            RuleSettings def = base.get(code);
            boolean enabled = def.enabled();
            String severity = def.severity();
            Map<String, Object> params = new LinkedHashMap<>(def.params());
            Object en = rm.get("enabled");
            if (en instanceof Boolean b) {
                enabled = b;
            } else if (en != null && ("true".equalsIgnoreCase(String.valueOf(en)) || "false".equalsIgnoreCase(String.valueOf(en)))) {
                enabled = Boolean.parseBoolean(String.valueOf(en));
            }
            Object sev = rm.get("severity");
            if (sev != null && List.of("BLOCKER", "WARNING", "INFO").contains(String.valueOf(sev))) {
                severity = String.valueOf(sev);
            }
            Object p = rm.get("params");
            if (p instanceof Map<?, ?> pm) {
                if ("R11_LOGIC_CONFLICT".equals(code) && pm.get("minLevelTenureMonthsForReadyNow") != null
                        && !pm.containsKey("minReadyNowTenureMonths")) {
                    params.put("minReadyNowTenureMonths", pm.get("minLevelTenureMonthsForReadyNow"));
                }
                if ("R08_RATIO_SUM_OR_SELF_REPORT_MISMATCH".equals(code)
                        && pm.get("tolerancePct") != null && !pm.containsKey("ratioTolerancePct")) {
                    params.put("ratioTolerancePct", pm.get("tolerancePct"));
                }
                for (Map.Entry<?, ?> entry : pm.entrySet()) {
                    params.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            base.put(code, new RuleSettings(enabled, severity, params));
        }
        return base;
    }

    public double doubleParam(String key, double fallback) {
        Object v = params.get(key);
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        if (v != null) {
            try {
                return Double.parseDouble(String.valueOf(v));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    public int intParam(String key, int fallback) {
        return (int) Math.round(doubleParam(key, fallback));
    }
}
