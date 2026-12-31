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
 * 日历待办 / 版本记录 / 需求 / 工作记录 的数据存储（{@code <dataDir>/plan.json}）。
 * 结构：{ todos: [...], versions: [{ ..., requirements: [...] }], backlog: [...], worklogs: [...] }。
 * 首次启动（文件不存在）时使用 {@code plan-default.json} 初始化空数据，不再写入示例数据。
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
            if (lng(data.get("updatedAt")) <= 0) {
                data.put("updatedAt", System.currentTimeMillis());
            }
            try {
                persist();
            } catch (Exception ignore) {
                // best-effort initial persist
            }
        } else {
            normalizeInto(loaded);
            if (lng(data.get("updatedAt")) <= 0) {
                long at = System.currentTimeMillis();
                try {
                    at = Files.getLastModifiedTime(file).toMillis();
                } catch (Exception ignore) {
                    // keep now
                }
                data.put("updatedAt", at);
            }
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
        empty.put("worklogs", new ArrayList<>());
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
        List<Map<String, Object>> worklogs = normalizeWorklogs(src.get("worklogs"));
        data.clear();
        data.put("todos", todos);
        data.put("versions", versions);
        data.put("backlog", backlog);
        data.put("worklogs", worklogs);
        data.put("updatedAt", lng(src.get("updatedAt")));
    }

    private static long lng(Object o) {
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    private static int sizeOf(Object o) {
        return o instanceof List<?> l ? l.size() : 0;
    }

    private static int totalItems(Map<String, Object> m) {
        if (m == null) {
            return 0;
        }
        return sizeOf(m.get("todos")) + sizeOf(m.get("versions")) + sizeOf(m.get("backlog")) + sizeOf(m.get("worklogs"));
    }

    private List<Map<String, Object>> normalizeWorklogs(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    Map<String, Object> w = stringKeyMap(m);
                    String id = str(w.get("id")).trim();
                    if (id.isEmpty()) {
                        continue;
                    }
                    String content = str(w.get("content"));
                    if (content.trim().isEmpty()) {
                        continue;
                    }
                    Map<String, Object> norm = new LinkedHashMap<>();
                    norm.put("id", id);
                    norm.put("date", str(w.get("date")));
                    norm.put("reqId", str(w.get("reqId")));
                    norm.put("content", content);
                    double hours = 0;
                    try {
                        hours = Double.parseDouble(str(w.get("hours")).trim());
                    } catch (Exception ignore) {
                        hours = 0;
                    }
                    if (hours < 0 || Double.isNaN(hours) || Double.isInfinite(hours)) {
                        hours = 0;
                    }
                    norm.put("hours", Math.round(hours * 10) / 10.0);
                    Object p = w.get("progress");
                    if (p == null || str(p).trim().isEmpty()) {
                        norm.put("progress", null);
                    } else {
                        double pn = 0;
                        try {
                            pn = Double.parseDouble(str(p).trim());
                        } catch (Exception ignore) {
                            pn = 0;
                        }
                        if (Double.isNaN(pn) || Double.isInfinite(pn)) {
                            pn = 0;
                        }
                        norm.put("progress", (int) Math.max(0, Math.min(100, Math.round(pn))));
                    }
                    out.add(norm);
                }
            }
        }
        return out;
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
                    List<Map<String, Object>> branches = new ArrayList<>();
                    List<String> branchKeys = new ArrayList<>();
                    if (r.get("branches") instanceof List<?> blist) {
                        for (Object bo : blist) {
                            String side = "frontend";
                            String name = "";
                            if (bo instanceof Map<?, ?> bm) {
                                Map<String, Object> b = stringKeyMap(bm);
                                side = "backend".equals(str(b.get("side")).trim()) ? "backend" : "frontend";
                                name = str(b.get("name")).trim();
                            } else if (bo != null) {
                                name = str(bo).trim();
                            }
                            if (name.isEmpty()) {
                                continue;
                            }
                            if (name.length() > 200) {
                                name = name.substring(0, 200);
                            }
                            String bkey = side + "|" + name;
                            if (branchKeys.contains(bkey)) {
                                continue;
                            }
                            branchKeys.add(bkey);
                            Map<String, Object> bn = new LinkedHashMap<>();
                            bn.put("side", side);
                            bn.put("name", name);
                            branches.add(bn);
                        }
                    }
                    norm.put("branches", branches);
                    List<String> services = new ArrayList<>();
                    Object svcRaw = r.get("services");
                    if (svcRaw instanceof List<?> slist) {
                        for (Object so : slist) {
                            String sv = str(so).trim();
                            if (!sv.isEmpty() && sv.length() <= 100 && !services.contains(sv) && services.size() < 100) {
                                services.add(sv);
                            }
                        }
                    } else if (svcRaw instanceof String sstr) {
                        for (String part : sstr.split("[,，;；\\n]")) {
                            String sv = part.trim();
                            if (!sv.isEmpty() && sv.length() <= 100 && !services.contains(sv) && services.size() < 100) {
                                services.add(sv);
                            }
                        }
                    }
                    norm.put("services", services);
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
        out.put("worklogs", data.getOrDefault("worklogs", new ArrayList<>()));
        out.put("updatedAt", lng(data.get("updatedAt")));
        return out;
    }

    public synchronized Map<String, Object> save(Map<String, Object> body) {
        Map<String, Object> src = body == null ? new LinkedHashMap<>() : new LinkedHashMap<>(body);
        // 旧版本客户端（未包含 worklogs 字段）保存时保留已有工作记录，避免误清空
        if (body != null && !body.containsKey("worklogs") && data.containsKey("worklogs")) {
            src.put("worklogs", data.get("worklogs"));
        }
        src.put("updatedAt", System.currentTimeMillis());
        normalizeInto(src);
        try {
            persist();
        } catch (Exception e) {
            throw new ApiException("保存日历/版本数据失败：" + e.getMessage());
        }
        return get();
    }

    /**
     * 云同步合并恢复：按根级 updatedAt 判断新旧（云盘较新则覆盖本地并写回 plan.json；
     * 本地较新或时间相同但内容不同则保留本地，并在冲突列表中报告）。
     */
    public synchronized Map<String, Object> mergeFromRemote(Map<String, Object> remote) {
        Map<String, Object> report = new LinkedHashMap<>();
        long localAt = lng(data.get("updatedAt"));
        long remoteAt = lng(remote == null ? null : remote.get("updatedAt"));
        int remoteTotal = totalItems(remote);
        if (remote == null || (remoteTotal == 0 && remoteAt <= 0)) {
            report.put("added", 0);
            report.put("updated", 0);
            report.put("keptLocal", 0);
            report.put("unchanged", 1);
            report.put("conflicts", new ArrayList<>());
            report.put("remoteUpdatedAt", remoteAt);
            report.put("localUpdatedAt", localAt);
            return report;
        }
        if (remoteAt > localAt) {
            normalizeInto(remote);
            data.put("updatedAt", remoteAt);
            try {
                persist();
            } catch (Exception e) {
                throw new ApiException("写回日历/版本数据失败：" + e.getMessage());
            }
            report.put("added", 0);
            report.put("updated", 1);
            report.put("keptLocal", 0);
            report.put("unchanged", 0);
            report.put("conflicts", new ArrayList<>());
            report.put("todos", sizeOf(data.get("todos")));
            report.put("versions", sizeOf(data.get("versions")));
            report.put("backlog", sizeOf(data.get("backlog")));
            report.put("worklogs", sizeOf(data.get("worklogs")));
        } else {
            boolean same;
            try {
                same = mapper.valueToTree(remote).equals(mapper.valueToTree(get()));
            } catch (Exception e) {
                same = false;
            }
            report.put("added", 0);
            report.put("updated", 0);
            if (same) {
                report.put("keptLocal", 0);
                report.put("unchanged", 1);
                report.put("conflicts", new ArrayList<>());
            } else {
                report.put("keptLocal", 1);
                report.put("unchanged", 0);
                List<String> conflicts = new ArrayList<>();
                if (remoteAt <= localAt) {
                    conflicts.add("日历待办 / 版本记录（保留本地较新数据）");
                }
                report.put("conflicts", conflicts);
            }
        }
        report.put("remoteUpdatedAt", remoteAt);
        report.put("localUpdatedAt", localAt);
        return report;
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
