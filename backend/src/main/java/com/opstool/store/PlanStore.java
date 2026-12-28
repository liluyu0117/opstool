package com.opstool.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.opstool.util.ApiException;
import com.opstool.util.AppPaths;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 日历待办 / 版本记录 / 需求 的数据存储（{@code <dataDir>/plan.json}）。
 * 结构：{ todos: [...], versions: [{ ..., requirements: [...] }], backlog: [...] }。
 * 首次启动（文件不存在）时加载 {@code plan-default.json} 作为示例数据。
 */
@Component
public class PlanStore {

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = AppPaths.dataDir();
    private final Path file = dir.resolve("plan.json");
    private final Map<String, Object> data = new LinkedHashMap<>();

    @PostConstruct
    public synchronized void load() {
        Map<String, Object> loaded = null;
        try {
            if (Files.exists(file)) {
                loaded = mapper.readValue(Files.readString(file, StandardCharsets.UTF_8),
                        new TypeReference<Map<String, Object>>() {});
            }
        } catch (Exception ignore) {
            loaded = null;
        }
        if (loaded == null) {
            loaded = loadDefault();
            normalizeInto(loaded);
            try {
                persist();
            } catch (Exception ignore) {
                // best-effort initial persist
            }
        } else {
            normalizeInto(loaded);
        }
    }

    private Map<String, Object> loadDefault() {
        try (InputStream in = getClass().getResourceAsStream("/plan-default.json")) {
            if (in != null) {
                return mapper.readValue(in.readAllBytes(), new TypeReference<Map<String, Object>>() {});
            }
        } catch (Exception ignore) {
            // fall through to empty state
        }
        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("todos", new ArrayList<>());
        empty.put("versions", new ArrayList<>());
        empty.put("backlog", new ArrayList<>());
        return empty;
    }

    @SuppressWarnings("unchecked")
    private void normalizeInto(Map<String, Object> raw) {
        Map<String, Object> src = raw == null ? new LinkedHashMap<>() : raw;
        List<Map<String, Object>> todos = new ArrayList<>();
        if (src.get("todos") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> t = stringKeyMap(m);
                    String id = str(t.get("id")).trim();
                    if (id.isEmpty()) {
                        continue;
                    }
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", id);
                    item.put("title", str(t.get("title")));
                    item.put("date", str(t.get("date")));
                    item.put("time", str(t.get("time")));
                    String cat = str(t.get("cat")).trim();
                    item.put("cat", cat.isEmpty() ? "work" : cat);
                    String prio = str(t.get("prio")).trim();
                    item.put("prio", prio.isEmpty() ? "normal" : prio);
                    item.put("note", str(t.get("note")));
                    item.put("done", Boolean.TRUE.equals(t.get("done")) || "true".equalsIgnoreCase(str(t.get("done"))));
                    todos.add(item);
                }
            }
        }
        List<Map<String, Object>> versions = new ArrayList<>();
        if (src.get("versions") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> v = stringKeyMap(m);
                    String id = str(v.get("id")).trim();
                    if (id.isEmpty()) {
                        continue;
                    }
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", id);
                    item.put("name", str(v.get("name")));
                    item.put("date", str(v.get("date")));
                    String st = str(v.get("status")).trim();
                    item.put("status", st.isEmpty() ? "plan" : st);
                    item.put("owner", str(v.get("owner")));
                    item.put("desc", str(v.get("desc")));
                    item.put("notes", str(v.get("notes")));
                    item.put("requirements", normalizeRequirements(v.get("requirements")));
                    versions.add(item);
                }
            }
        }
        List<Map<String, Object>> backlog = normalizeRequirements(src.get("backlog"));
        data.clear();
        data.put("todos", todos);
        data.put("versions", versions);
        data.put("backlog", backlog);
    }

    private List<Map<String, Object>> normalizeRequirements(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    Map<String, Object> r = stringKeyMap(m);
                    String id = str(r.get("id")).trim();
                    if (id.isEmpty()) {
                        continue;
                    }
                    Map<String, Object> norm = new LinkedHashMap<>();
                    norm.put("id", id);
                    norm.put("title", str(r.get("title")));
                    norm.put("content", str(r.get("content")));
                    norm.put("owner", str(r.get("owner")));
                    String st = str(r.get("status")).trim();
                    norm.put("status", st.isEmpty() ? "todo" : st);
                    String prio = str(r.get("prio")).trim();
                    norm.put("prio", prio.isEmpty() ? "normal" : prio);
                    out.add(norm);
                }
            }
        }
        return out;
    }

    public synchronized Map<String, Object> get() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("todos", data.getOrDefault("todos", new ArrayList<>()));
        out.put("versions", data.getOrDefault("versions", new ArrayList<>()));
        out.put("backlog", data.getOrDefault("backlog", new ArrayList<>()));
        return out;
    }

    public synchronized Map<String, Object> save(Map<String, Object> body) {
        if (body == null) {
            body = new LinkedHashMap<>();
        }
        normalizeInto(body);
        try {
            persist();
        } catch (Exception e) {
            throw new ApiException("保存日历/版本数据失败：" + e.getMessage());
        }
        return get();
    }

    private void persist() throws Exception {
        Files.createDirectories(dir);
        Files.writeString(file, mapper.writeValueAsString(data), StandardCharsets.UTF_8);
    }

    private static Map<String, Object> stringKeyMap(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            out.put(String.valueOf(e.getKey()), e.getValue());
        }
        return out;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
