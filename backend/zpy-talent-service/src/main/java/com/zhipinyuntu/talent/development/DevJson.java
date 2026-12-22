package com.zhipinyuntu.talent.development;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSONB 与请求体 Map 安全转换工具（只处理 String/Number/Boolean/Map/List，不依赖时间模块序列化）。
 */
public final class DevJson {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private DevJson() {
    }

    public static String toJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("JSON 序列化失败", ex);
        }
    }

    public static <T> T fromJson(String json, TypeReference<T> type, T fallback) {
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            T v = MAPPER.readValue(json, type);
            return v == null ? fallback : v;
        } catch (Exception ex) {
            return fallback;
        }
    }

    public static Map<String, Object> mapFromJson(String json) {
        Map<String, Object> m = fromJson(json, new TypeReference<Map<String, Object>>() { }, null);
        return m == null ? null : m;
    }

    public static Map<String, Object> mapFromJsonOrEmpty(String json) {
        Map<String, Object> m = mapFromJson(json);
        return m == null ? new LinkedHashMap<>() : m;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> listFromJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            Object v = MAPPER.readValue(json, Object.class);
            if (v instanceof List<?> l) {
                return new ArrayList<>(l);
            }
            if (v instanceof Map<?, ?> m) {
                Object items = m.get("items");
                if (items instanceof List<?> l2) {
                    return new ArrayList<>(l2);
                }
            }
            return null;
        } catch (Exception ex) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asMap(Object o) {
        if (!(o instanceof Map<?, ?> m)) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            if (e.getKey() != null) {
                out.put(String.valueOf(e.getKey()), e.getValue());
            }
        }
        return out;
    }

    public static List<Object> asList(Object o) {
        if (!(o instanceof List<?> l)) {
            return null;
        }
        return new ArrayList<>(l);
    }

    public static String str(Object o) {
        if (o == null) {
            return null;
        }
        String s = o instanceof String ? (String) o : String.valueOf(o);
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    public static String strOrEmpty(Object o) {
        String s = str(o);
        return s == null ? "" : s;
    }

    public static Long toLong(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof Number n) {
            return n.longValue();
        }
        String s = str(o);
        if (s == null) {
            return null;
        }
        return Long.parseLong(s);
    }

    public static Integer toInt(Object o) {
        Long l = toLong(o);
        return l == null ? null : l.intValue();
    }

    public static int intOr(Object o, int fallback) {
        try {
            Integer v = toInt(o);
            return v == null ? fallback : v;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    public static Boolean toBool(Object o) {
        if (o instanceof Boolean b) {
            return b;
        }
        if (o != null) {
            String s = String.valueOf(o).trim();
            if ("true".equalsIgnoreCase(s)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(s)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    public static boolean boolOr(Object o, boolean fallback) {
        Boolean b = toBool(o);
        return b == null ? fallback : b;
    }

    public static List<String> stringList(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            for (Object item : l) {
                String s = str(item);
                if (s != null) {
                    out.add(s);
                }
            }
        } else if (o instanceof String s && !s.isBlank()) {
            for (String part : s.split("[,，、;；]")) {
                String t = str(part);
                if (t != null) {
                    out.add(t);
                }
            }
        }
        return out;
    }

    public static LocalDate toDate(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof LocalDate d) {
            return d;
        }
        String s = str(o);
        if (s == null) {
            return null;
        }
        if (s.length() > 10 && s.charAt(10) == 'T') {
            return LocalDate.parse(s.substring(0, 10));
        }
        return LocalDate.parse(s);
    }

    public static String iso(LocalDate d) {
        return d == null ? null : d.toString();
    }

    public static String iso(OffsetDateTime t) {
        return t == null ? null : t.toString();
    }
}
