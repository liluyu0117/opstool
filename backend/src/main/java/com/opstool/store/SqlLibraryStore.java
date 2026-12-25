package com.opstool.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.opstool.util.ApiException;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Global SQL script library. Scripts are intentionally NOT bound to a connection or database:
 * the same script can be run against any environment by picking a target when executing it.
 */
@Component
public class SqlLibraryStore {

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = Paths.get(System.getProperty("user.home"), ".opstool");
    private final Path file = dir.resolve("sql_library.json");
    private final List<String> defaultCategories = List.of("上线前执行", "取数 SQL", "数据修复", "运维");

    private List<Map<String, Object>> scripts = new ArrayList<>();
    private List<String> categories = new ArrayList<>(defaultCategories);

    @PostConstruct
    public synchronized void load() {
        try {
            if (Files.exists(file)) {
                Map<String, Object> data = mapper.readValue(Files.readString(file, StandardCharsets.UTF_8),
                        new TypeReference<Map<String, Object>>() {});
                scripts = loadScripts(data.get("scripts"));
                categories = new ArrayList<>();
                Object cs = data.get("categories");
                if (cs instanceof List<?> list) {
                    for (Object o : list) {
                        String c = str(o).trim();
                        if (!c.isEmpty() && !categories.contains(c)) {
                            categories.add(c);
                        }
                    }
                }
                for (String d : defaultCategories) {
                    if (!categories.contains(d)) {
                        categories.add(d);
                    }
                }
            } else {
                persist();
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to read sql library: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> loadScripts(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> list) {
            for (Object x : list) {
                if (x instanceof Map<?, ?> m) {
                    out.add((Map<String, Object>) m);
                }
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOf(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> list) {
            for (Object x : list) {
                if (x instanceof Map<?, ?> m) {
                    out.add((Map<String, Object>) m);
                }
            }
        }
        return out;
    }

    private synchronized void persist() {
        try {
            if (!Files.exists(dir)) {
                Files.createDirectories(dir);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("categories", categories);
            data.put("scripts", scripts);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, mapper.writeValueAsString(data), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new ApiException("保存 SQL 库失败: " + e.getMessage());
        }
    }

    public synchronized Map<String, Object> listAll() {
        List<Map<String, Object>> sorted = new ArrayList<>(scripts);
        sorted.sort((a, b) -> Long.compare(num(b.get("updatedAt")), num(a.get("updatedAt"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scripts", sorted);
        out.put("categories", new ArrayList<>(categories));
        return out;
    }

    private Map<String, Object> find(String id) {
        for (Map<String, Object> s : scripts) {
            if (str(s.get("id")).equals(id)) {
                return s;
            }
        }
        return null;
    }

    public synchronized Map<String, Object> get(String id) {
        Map<String, Object> s = find(id);
        if (s == null) {
            throw new ApiException("脚本不存在");
        }
        return s;
    }

    public synchronized Map<String, Object> create(Map<String, Object> body) {
        String name = str(body.get("name")).trim();
        if (name.isEmpty()) {
            name = "未命名 SQL";
        }
        long now = System.currentTimeMillis();
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("id", UUID.randomUUID().toString());
        s.put("name", name);
        s.put("description", str(body.get("description")).trim());
        s.put("category", ensureCategory(str(body.get("category")).trim()));
        s.put("tags", normTags(body.get("tags")));
        s.put("sql", str(body.get("sql")));
        s.put("version", 1);
        s.put("createdAt", now);
        s.put("updatedAt", now);
        s.put("versions", new ArrayList<>());
        s.put("executions", new ArrayList<>());
        scripts.add(s);
        persist();
        return s;
    }

    public synchronized Map<String, Object> update(String id, Map<String, Object> body) {
        Map<String, Object> s = find(id);
        if (s == null) {
            throw new ApiException("脚本不存在");
        }
        String oldSql = str(s.get("sql"));
        String newSql = body.containsKey("sql") ? str(body.get("sql")) : oldSql;
        if (!oldSql.equals(newSql)) {
            List<Map<String, Object>> versions = listOf(s.get("versions"));
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("version", s.get("version"));
            v.put("sql", oldSql);
            v.put("updatedAt", s.get("updatedAt"));
            v.put("note", "保存前版本");
            versions.add(0, v);
            while (versions.size() > 20) {
                versions.remove(versions.size() - 1);
            }
            s.put("versions", versions);
            s.put("version", (int) num(s.get("version")) + 1);
        }
        if (body.containsKey("name") && !str(body.get("name")).trim().isEmpty()) {
            s.put("name", str(body.get("name")).trim());
        }
        if (body.containsKey("description")) {
            s.put("description", str(body.get("description")).trim());
        }
        if (body.containsKey("category")) {
            s.put("category", ensureCategory(str(body.get("category")).trim()));
        }
        if (body.containsKey("tags")) {
            s.put("tags", normTags(body.get("tags")));
        }
        s.put("sql", newSql);
        s.put("updatedAt", System.currentTimeMillis());
        persist();
        return s;
    }

    public synchronized void delete(String id) {
        boolean removed = scripts.removeIf(s -> str(s.get("id")).equals(id));
        if (!removed) {
            throw new ApiException("脚本不存在");
        }
        persist();
    }

    public synchronized Map<String, Object> addExecution(String id, Map<String, Object> body) {
        Map<String, Object> s = find(id);
        if (s == null) {
            throw new ApiException("脚本不存在");
        }
        List<Map<String, Object>> ex = listOf(s.get("executions"));
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("at", System.currentTimeMillis());
        e.put("connId", str(body.get("connId")));
        e.put("connName", str(body.get("connName")));
        e.put("host", str(body.get("host")));
        e.put("db", str(body.get("db")));
        e.put("elapsedMs", num(body.get("elapsedMs")));
        e.put("success", Boolean.TRUE.equals(body.get("success")) || "true".equalsIgnoreCase(str(body.get("success"))));
        e.put("summary", str(body.get("summary")));
        e.put("error", str(body.get("error")));
        ex.add(0, e);
        while (ex.size() > 50) {
            ex.remove(ex.size() - 1);
        }
        s.put("executions", ex);
        persist();
        return s;
    }

    public synchronized Map<String, Object> importItems(Map<String, Object> body) {
        int count = 0;
        if (body.get("items") instanceof List<?> items) {
            for (Object o : items) {
                if (!(o instanceof Map<?, ?> m)) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", m.get("name"));
                String db = str(m.get("db")).trim();
                item.put("description", db.isEmpty() ? "从连接已保存查询导入" : "从连接已保存查询导入 · 原库：" + db);
                item.put("category", "取数 SQL");
                item.put("tags", List.of("导入"));
                item.put("sql", m.get("sql"));
                Map<String, Object> created = create(item);
                String upd = str(m.get("updatedAt"));
                if (!upd.isEmpty()) {
                    try {
                        created.put("updatedAt", Long.parseLong(upd));
                    } catch (Exception ignore) {
                        // keep created timestamp
                    }
                }
                count++;
            }
            if (count > 0) {
                persist();
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("imported", count);
        return out;
    }

    /**
     * Merge cloud SQL library data into local scripts.
     * - remote-only scripts are added; local-only scripts are kept
     * - same id: larger updatedAt wins for fields; versions & executions are unioned
     * - categories are unioned
     */
    public synchronized Map<String, Object> mergeFromRemote(Map<String, Object> remote) {
        int added = 0;
        int updated = 0;
        int keptLocal = 0;
        int unchanged = 0;
        List<String> conflicts = new ArrayList<>();
        if (remote != null) {
            if (remote.get("categories") instanceof List<?> list) {
                for (Object o : list) {
                    String c = str(o).trim();
                    if (!c.isEmpty() && !categories.contains(c)) {
                        categories.add(c);
                    }
                }
            }
            for (Map<String, Object> rs : loadScripts(remote.get("scripts"))) {
                String id = str(rs.get("id"));
                if (id.isEmpty()) {
                    continue;
                }
                Map<String, Object> rn = normalizeScript(rs);
                Map<String, Object> ls = find(id);
                if (ls == null) {
                    scripts.add(rn);
                    added++;
                    continue;
                }
                long lt = num(ls.get("updatedAt"));
                long rt = num(rn.get("updatedAt"));
                List<Map<String, Object>> localVersions = listOf(ls.get("versions"));
                List<Map<String, Object>> localExecs = listOf(ls.get("executions"));
                List<Map<String, Object>> mergedVersions = mergeVersions(localVersions, listOf(rn.get("versions")));
                List<Map<String, Object>> mergedExecs = mergeExecutions(localExecs, listOf(rn.get("executions")));
                boolean historyChanged = mergedVersions.size() != localVersions.size() || mergedExecs.size() != localExecs.size();
                boolean sameFields = sameScriptFields(ls, rn);
                if (rt > lt) {
                    ls.put("name", rn.get("name"));
                    ls.put("description", rn.get("description"));
                    ls.put("category", rn.get("category"));
                    ls.put("tags", rn.get("tags"));
                    ls.put("sql", rn.get("sql"));
                    ls.put("version", rn.get("version"));
                    ls.put("createdAt", rn.get("createdAt"));
                    ls.put("updatedAt", rn.get("updatedAt"));
                    ls.put("versions", mergedVersions);
                    ls.put("executions", mergedExecs);
                    if (!sameFields || historyChanged) {
                        updated++;
                    } else {
                        unchanged++;
                    }
                } else if (rt < lt) {
                    if (historyChanged) {
                        ls.put("versions", mergedVersions);
                        ls.put("executions", mergedExecs);
                    }
                    if (!sameFields) {
                        keptLocal++;
                        conflicts.add(str(ls.get("name")));
                    } else if (historyChanged) {
                        updated++;
                    } else {
                        unchanged++;
                    }
                } else {
                    if (historyChanged) {
                        ls.put("versions", mergedVersions);
                        ls.put("executions", mergedExecs);
                    }
                    if (!sameFields) {
                        keptLocal++;
                        conflicts.add(str(ls.get("name")));
                    } else if (historyChanged) {
                        updated++;
                    } else {
                        unchanged++;
                    }
                }
            }
        }
        if (added + updated > 0) {
            persist();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("added", added);
        out.put("updated", updated);
        out.put("keptLocal", keptLocal);
        out.put("unchanged", unchanged);
        out.put("conflicts", conflicts);
        return out;
    }

    private static Map<String, Object> normalizeScript(Map<String, Object> rs) {
        Map<String, Object> m = new LinkedHashMap<>(rs);
        m.put("id", str(m.get("id")));
        if (str(m.get("name")).trim().isEmpty()) {
            m.put("name", "未命名 SQL");
        }
        m.put("description", str(m.get("description")));
        if (str(m.get("category")).trim().isEmpty()) {
            m.put("category", "未分类");
        }
        m.put("tags", normTags(m.get("tags")));
        m.put("sql", str(m.get("sql")));
        m.put("version", (int) Math.max(1, num(m.get("version"))));
        long now = System.currentTimeMillis();
        if (num(m.get("createdAt")) <= 0) {
            m.put("createdAt", now);
        }
        if (num(m.get("updatedAt")) <= 0) {
            m.put("updatedAt", num(m.get("createdAt")));
        }
        m.put("versions", listOf(m.get("versions")));
        m.put("executions", listOf(m.get("executions")));
        return m;
    }

    private static boolean sameScriptFields(Map<String, Object> a, Map<String, Object> b) {
        if (!Objects.equals(str(a.get("name")), str(b.get("name")))) return false;
        if (!Objects.equals(str(a.get("description")), str(b.get("description")))) return false;
        if (!Objects.equals(str(a.get("category")), str(b.get("category")))) return false;
        if (!Objects.equals(str(a.get("sql")), str(b.get("sql")))) return false;
        if (!Objects.equals(normTags(a.get("tags")), normTags(b.get("tags")))) return false;
        return true;
    }

    private static List<Map<String, Object>> mergeVersions(List<Map<String, Object>> a, List<Map<String, Object>> b) {
        Map<String, Map<String, Object>> uniq = new LinkedHashMap<>();
        for (Map<String, Object> row : a) {
            uniq.put(str(row.get("version")) + "|" + str(row.get("sql")), row);
        }
        for (Map<String, Object> row : b) {
            uniq.putIfAbsent(str(row.get("version")) + "|" + str(row.get("sql")), row);
        }
        List<Map<String, Object>> out = new ArrayList<>(uniq.values());
        out.sort((x, y) -> Long.compare(num(y.get("version")), num(x.get("version"))));
        while (out.size() > 20) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    private static List<Map<String, Object>> mergeExecutions(List<Map<String, Object>> a, List<Map<String, Object>> b) {
        Map<String, Map<String, Object>> uniq = new LinkedHashMap<>();
        for (Map<String, Object> row : a) {
            uniq.put(execKey(row), row);
        }
        for (Map<String, Object> row : b) {
            uniq.putIfAbsent(execKey(row), row);
        }
        List<Map<String, Object>> out = new ArrayList<>(uniq.values());
        out.sort((x, y) -> Long.compare(num(y.get("at")), num(x.get("at"))));
        while (out.size() > 50) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    private static String execKey(Map<String, Object> e) {
        return str(e.get("at")) + "|" + str(e.get("connId")) + "|" + str(e.get("db")) + "|" + str(e.get("success")) + "|" + str(e.get("summary")) + "|" + str(e.get("error"));
    }

    private String ensureCategory(String c) {
        String name = c == null ? "" : c.trim();
        if (name.isEmpty()) {
            name = "未分类";
        }
        if (!categories.contains(name)) {
            categories.add(name);
        }
        return name;
    }

    private static List<String> normTags(Object o) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (o instanceof List<?> list) {
            for (Object x : list) {
                String t = str(x).trim();
                if (!t.isEmpty()) {
                    set.add(t);
                }
            }
        } else if (o instanceof String s) {
            for (String part : s.split("[,，\\s]+")) {
                String t = part.trim();
                if (!t.isEmpty()) {
                    set.add(t);
                }
            }
        }
        return new ArrayList<>(set);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static long num(Object o) {
        if (o instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(o));
        } catch (Exception e) {
            return 0L;
        }
    }
}
