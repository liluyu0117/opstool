package com.opstool.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.opstool.util.ApiException;
import com.opstool.util.AppPaths;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Persists API request collections and history in {@code <dataDir>/api_requests.json} and
 * {@code <dataDir>/api_history.json}.
 */
@Component
public class ApiRequestStore {

    private static final int MAX_HISTORY = 100;

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = AppPaths.dataDir();
    private final Path savedFile = dir.resolve("api_requests.json");
    private final Path historyFile = dir.resolve("api_history.json");
    private final Map<String, Object> saved = new LinkedHashMap<>();
    private final List<Map<String, Object>> history = new ArrayList<>();

    @PostConstruct
    public synchronized void load() {
        saved.put("groups", new ArrayList<>(List.of("默认")));
        saved.put("items", new ArrayList<>());
        try {
            if (Files.exists(savedFile)) {
                Map<String, Object> loaded = mapper.readValue(Files.readString(savedFile, StandardCharsets.UTF_8),
                        new TypeReference<Map<String, Object>>() {});
                if (loaded != null) {
                    List<String> groups = new ArrayList<>();
                    if (loaded.get("groups") instanceof List<?> l) {
                        for (Object o : l) {
                            String g = o == null ? "" : String.valueOf(o).trim();
                            if (!g.isEmpty() && !groups.contains(g)) {
                                groups.add(g);
                            }
                        }
                    }
                    if (!groups.contains("默认")) {
                        groups.add(0, "默认");
                    }
                    List<Map<String, Object>> itemsOut = new ArrayList<>();
                    if (loaded.get("items") instanceof List<?> l) {
                        for (Object o : l) {
                            if (o instanceof Map<?, ?> m) {
                                Map<String, Object> copy = new LinkedHashMap<>();
                                for (Map.Entry<?, ?> e : m.entrySet()) {
                                    copy.put(String.valueOf(e.getKey()), e.getValue());
                                }
                                if (copy.get("id") != null) {
                                    if (copy.get("group") == null || String.valueOf(copy.get("group")).trim().isEmpty()) {
                                        copy.put("group", "默认");
                                    }
                                    String g = String.valueOf(copy.get("group"));
                                    if (!groups.contains(g)) {
                                        groups.add(g);
                                    }
                                    itemsOut.add(copy);
                                }
                            }
                        }
                    }
                    saved.put("groups", groups);
                    saved.put("items", itemsOut);
                }
            }
        } catch (Exception ignore) {
            // corrupt file: start fresh
        }
        try {
            if (Files.exists(historyFile)) {
                List<Map<String, Object>> loaded = mapper.readValue(Files.readString(historyFile, StandardCharsets.UTF_8),
                        new TypeReference<List<Map<String, Object>>>() {});
                history.clear();
                if (loaded != null) {
                    history.addAll(loaded.subList(0, Math.min(loaded.size(), MAX_HISTORY)));
                }
            }
        } catch (Exception ignore) {
            history.clear();
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> savedItems() {
        Object o = saved.get("items");
        if (!(o instanceof List<?>)) {
            List<Map<String, Object>> list = new ArrayList<>();
            saved.put("items", list);
            return list;
        }
        return (List<Map<String, Object>>) o;
    }

    @SuppressWarnings("unchecked")
    private List<String> savedGroups() {
        Object o = saved.get("groups");
        if (!(o instanceof List<?>)) {
            List<String> list = new ArrayList<>(List.of("默认"));
            saved.put("groups", list);
            return list;
        }
        return (List<String>) o;
    }

    public synchronized Map<String, Object> listSaved() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("groups", new ArrayList<>(savedGroups()));
        out.put("items", new ArrayList<>(savedItems()));
        return out;
    }

    public synchronized Map<String, Object> saveItem(Map<String, Object> body) {
        if (body == null) {
            body = new LinkedHashMap<>();
        }
        String name = str(body.get("name")).trim();
        if (name.isEmpty()) {
            name = "未命名接口";
        }
        String group = str(body.get("group")).trim();
        if (group.isEmpty()) {
            group = "默认";
        }
        if (!savedGroups().contains(group)) {
            savedGroups().add(group);
        }
        List<Object> tags = body.get("tags") instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
        Object request = body.get("request") == null ? new LinkedHashMap<>() : body.get("request");
        long now = System.currentTimeMillis();
        String id = str(body.get("id")).trim();
        Map<String, Object> item = null;
        if (!id.isEmpty()) {
            for (Map<String, Object> it : savedItems()) {
                if (id.equals(str(it.get("id")))) {
                    item = it;
                    break;
                }
            }
        }
        if (item == null) {
            item = new LinkedHashMap<>();
            item.put("id", id.isEmpty() ? UUID.randomUUID().toString() : id);
            item.put("createdAt", now);
            savedItems().add(0, item);
        }
        item.put("name", name);
        item.put("group", group);
        item.put("tags", tags);
        item.put("request", request);
        item.put("updatedAt", now);
        persist(savedFile, saved);
        return new LinkedHashMap<>(item);
    }

    /**
     * 合并导入接口（Postman / OpenAPI / Swagger / YApi / HAR / Insomnia / OpsTool 备份）。
     * body: { groups: [目录名...], items: [{name, group, tags, request}] }。
     * 已存在（同目录 + 同名 + 同方法 + 同 URL）的接口会跳过，避免重复导入。
     */
    public synchronized Map<String, Object> importItems(Map<String, Object> body) {
        if (body == null) {
            body = new LinkedHashMap<>();
        }
        List<String> inGroups = new ArrayList<>();
        if (body.get("groups") instanceof List<?> gl) {
            for (Object o : gl) {
                String g = o == null ? "" : String.valueOf(o).trim();
                if (g.length() > 40) {
                    g = g.substring(0, 40);
                }
                if (!g.isEmpty()) {
                    inGroups.add(g);
                }
            }
        }
        List<Map<String, Object>> inItems = new ArrayList<>();
        if (body.get("items") instanceof List<?> il) {
            for (Object o : il) {
                if (o instanceof Map<?, ?> m) {
                    inItems.add(stringKeyMap(m));
                }
            }
        }
        if (inItems.isEmpty()) {
            throw new ApiException("没有可导入的接口");
        }
        if (inItems.size() > 2000) {
            inItems = inItems.subList(0, 2000);
        }
        String mode = str(body.get("mode")).trim().toLowerCase();
        if (!mode.equals("overwrite") && !mode.equals("duplicate")) {
            mode = "skip";
        }
        Map<String, Map<String, Object>> existing = new LinkedHashMap<>();
        for (Map<String, Object> it : savedItems()) {
            existing.putIfAbsent(importKey(str(it.get("group")), str(it.get("name")), it.get("request")), it);
        }
        List<String> groups = savedGroups();
        long now = System.currentTimeMillis();
        List<Map<String, Object>> newItems = new ArrayList<>();
        int skipped = 0;
        int updated = 0;
        for (Map<String, Object> src : inItems) {
            String name = str(src.get("name")).trim();
            if (name.isEmpty()) {
                name = "未命名接口";
            }
            String group = str(src.get("group")).trim();
            if (group.isEmpty()) {
                group = "默认";
            }
            if (group.length() > 40) {
                group = group.substring(0, 40);
            }
            Map<String, Object> req = src.get("request") instanceof Map<?, ?> rm ? stringKeyMap(rm) : new LinkedHashMap<>();
            List<Object> tags = src.get("tags") instanceof List<?> tl ? new ArrayList<>(tl) : new ArrayList<>();
            String key = importKey(group, name, req);
            Map<String, Object> hit = existing.get(key);
            if (hit != null && !"duplicate".equals(mode)) {
                if ("overwrite".equals(mode)) {
                    hit.put("name", name);
                    hit.put("group", group);
                    hit.put("tags", tags);
                    hit.put("request", req);
                    hit.put("updatedAt", now);
                    if (!groups.contains(group)) {
                        groups.add(group);
                    }
                    updated++;
                } else {
                    skipped++;
                }
                continue;
            }
            if (!groups.contains(group)) {
                groups.add(group);
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", UUID.randomUUID().toString());
            item.put("name", name);
            item.put("group", group);
            item.put("tags", tags);
            item.put("request", req);
            item.put("createdAt", now);
            item.put("updatedAt", now);
            newItems.add(item);
            if (!"duplicate".equals(mode)) {
                existing.put(key, item);
            }
        }
        for (String g : inGroups) {
            if (!groups.contains(g)) {
                groups.add(g);
            }
        }
        if (!newItems.isEmpty() || updated > 0) {
            if (!newItems.isEmpty()) {
                savedItems().addAll(0, newItems);
            }
            persist(savedFile, saved);
        }
        Map<String, Object> out = listSaved();
        out.put("imported", newItems.size());
        out.put("updated", updated);
        out.put("skipped", skipped);
        out.put("total", inItems.size());
        out.put("mode", mode);
        return out;
    }

    private static Map<String, Object> stringKeyMap(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            out.put(String.valueOf(e.getKey()), e.getValue());
        }
        return out;
    }

    private static String importKey(String group, String name, Object request) {
        Map<String, Object> r = request instanceof Map<?, ?> m ? stringKeyMap(m) : new LinkedHashMap<>();
        return (group == null || group.isEmpty() ? "默认" : group) + "|" + (name == null ? "" : name) + "|"
                + str(r.get("method")).toUpperCase() + "|" + str(r.get("url")).trim();
    }

    public synchronized Map<String, Object> addGroup(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            throw new ApiException("目录名称不能为空");
        }
        if (n.length() > 40) {
            n = n.substring(0, 40);
        }
        if (savedGroups().contains(n)) {
            throw new ApiException("目录已存在: " + n);
        }
        savedGroups().add(n);
        persist(savedFile, saved);
        return listSaved();
    }

    public synchronized Map<String, Object> renameGroup(String oldName, String newName) {
        String from = oldName == null ? "" : oldName.trim();
        String to = newName == null ? "" : newName.trim();
        if ("默认".equals(from)) {
            throw new ApiException("默认目录不能重命名");
        }
        if (!savedGroups().contains(from)) {
            throw new ApiException("目录不存在: " + from);
        }
        if (to.isEmpty()) {
            throw new ApiException("目录名称不能为空");
        }
        if (to.length() > 40) {
            to = to.substring(0, 40);
        }
        if (!to.equals(from) && savedGroups().contains(to)) {
            throw new ApiException("目录已存在: " + to);
        }
        List<String> groups = savedGroups();
        int idx = groups.indexOf(from);
        if (idx >= 0) {
            groups.set(idx, to);
        }
        for (Map<String, Object> it : savedItems()) {
            if (from.equals(str(it.get("group")))) {
                it.put("group", to);
            }
        }
        persist(savedFile, saved);
        return listSaved();
    }

    public synchronized Map<String, Object> deleteGroup(String name) {
        String n = name == null ? "" : name.trim();
        if ("默认".equals(n)) {
            throw new ApiException("默认目录不能删除");
        }
        if (!savedGroups().remove(n)) {
            throw new ApiException("目录不存在: " + n);
        }
        for (Map<String, Object> it : savedItems()) {
            if (n.equals(str(it.get("group")))) {
                it.put("group", "默认");
            }
        }
        persist(savedFile, saved);
        return listSaved();
    }

    /**
     * Merge cloud API collections into local data.
     * - groups are unioned; local-only groups/items are kept
     * - same id: larger updatedAt wins for fields
     * - same updatedAt but different content: keep local and report a conflict
     */
    public synchronized Map<String, Object> mergeFromRemote(Map<String, Object> remote) {
        int added = 0;
        int updated = 0;
        int keptLocal = 0;
        int unchanged = 0;
        int groupsAdded = 0;
        boolean changed = false;
        List<String> conflicts = new ArrayList<>();
        if (remote != null) {
            List<String> groups = savedGroups();
            if (remote.get("groups") instanceof List<?> gl) {
                for (Object o : gl) {
                    String g = o == null ? "" : String.valueOf(o).trim();
                    if (g.length() > 40) {
                        g = g.substring(0, 40);
                    }
                    if (!g.isEmpty() && !groups.contains(g)) {
                        groups.add(g);
                        groupsAdded++;
                        changed = true;
                    }
                }
            }
            if (remote.get("items") instanceof List<?> il) {
                for (Object o : il) {
                    if (!(o instanceof Map<?, ?> raw)) {
                        continue;
                    }
                    Map<String, Object> src = stringKeyMap(raw);
                    String id = str(src.get("id")).trim();
                    if (id.isEmpty()) {
                        continue;
                    }
                    String name = str(src.get("name")).trim();
                    if (name.isEmpty()) {
                        name = "未命名接口";
                    }
                    String group = str(src.get("group")).trim();
                    if (group.isEmpty()) {
                        group = "默认";
                    }
                    if (group.length() > 40) {
                        group = group.substring(0, 40);
                    }
                    List<Object> tags = src.get("tags") instanceof List<?> tl ? new ArrayList<>(tl) : new ArrayList<>();
                    Map<String, Object> req = src.get("request") instanceof Map<?, ?> rm ? stringKeyMap(rm) : new LinkedHashMap<>();
                    long rt = num(src.get("updatedAt"));
                    long ct = num(src.get("createdAt"));
                    if (rt <= 0) {
                        rt = ct;
                    }
                    Map<String, Object> hit = null;
                    for (Map<String, Object> it : savedItems()) {
                        if (id.equals(str(it.get("id")))) {
                            hit = it;
                            break;
                        }
                    }
                    if (hit == null) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("id", id);
                        item.put("name", name);
                        item.put("group", group);
                        item.put("tags", tags);
                        item.put("request", req);
                        item.put("createdAt", ct > 0 ? ct : (rt > 0 ? rt : System.currentTimeMillis()));
                        item.put("updatedAt", rt > 0 ? rt : System.currentTimeMillis());
                        savedItems().add(item);
                        added++;
                        changed = true;
                        if (!groups.contains(group)) {
                            groups.add(group);
                            groupsAdded++;
                        }
                        continue;
                    }
                    long lt = num(hit.get("updatedAt"));
                    if (lt <= 0) {
                        lt = num(hit.get("createdAt"));
                    }
                    boolean same = sameApiItem(hit, name, group, tags, req);
                    if (rt > lt) {
                        if (!same) {
                            hit.put("name", name);
                            hit.put("group", group);
                            hit.put("tags", tags);
                            hit.put("request", req);
                            hit.put("updatedAt", rt);
                            if (!groups.contains(group)) {
                                groups.add(group);
                                groupsAdded++;
                            }
                            updated++;
                            changed = true;
                        } else {
                            hit.put("updatedAt", rt);
                            changed = true;
                            unchanged++;
                        }
                    } else if (!same) {
                        keptLocal++;
                        conflicts.add(name);
                    } else {
                        unchanged++;
                    }
                }
            }
        }
        if (changed) {
            persist(savedFile, saved);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("added", added);
        out.put("updated", updated);
        out.put("keptLocal", keptLocal);
        out.put("unchanged", unchanged);
        out.put("conflicts", conflicts);
        out.put("groupsAdded", groupsAdded);
        out.put("total", savedItems().size());
        return out;
    }

    private boolean sameApiItem(Map<String, Object> local, String name, String group, List<Object> tags, Map<String, Object> req) {
        Map<String, Object> current = new LinkedHashMap<>();
        current.put("name", str(local.get("name")));
        current.put("group", str(local.get("group")));
        current.put("tags", local.get("tags") instanceof List<?> tl ? new ArrayList<>(tl) : new ArrayList<>());
        current.put("request", local.get("request") instanceof Map<?, ?> rm ? stringKeyMap(rm) : new LinkedHashMap<>());
        Map<String, Object> incoming = new LinkedHashMap<>();
        incoming.put("name", name);
        incoming.put("group", group);
        incoming.put("tags", tags);
        incoming.put("request", req);
        try {
            return mapper.valueToTree(current).equals(mapper.valueToTree(incoming));
        } catch (Exception e) {
            return false;
        }
    }

    private static long num(Object o) {
        if (o instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(str(o).trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    public synchronized void deleteItem(String id) {
        boolean removed = savedItems().removeIf(it -> id.equals(str(it.get("id"))));
        if (removed) {
            persist(savedFile, saved);
        }
    }

    public synchronized List<Map<String, Object>> listHistory() {
        return new ArrayList<>(history);
    }

    public synchronized Map<String, Object> addHistory(Map<String, Object> request, Map<String, Object> summary) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", UUID.randomUUID().toString());
        entry.put("at", System.currentTimeMillis());
        entry.put("method", str(summary.get("method")));
        entry.put("url", str(summary.get("url")));
        entry.put("status", summary.get("status"));
        entry.put("statusText", summary.get("statusText"));
        entry.put("ok", summary.get("ok"));
        entry.put("error", summary.get("error"));
        entry.put("durationMs", summary.get("durationMs"));
        entry.put("size", summary.get("bodySize"));
        entry.put("request", request);
        history.add(0, entry);
        while (history.size() > MAX_HISTORY) {
            history.remove(history.size() - 1);
        }
        persist(historyFile, history);
        return entry;
    }

    public synchronized void deleteHistory(String id) {
        if (history.removeIf(e -> id.equals(str(e.get("id"))))) {
            persist(historyFile, history);
        }
    }

    public synchronized void clearHistory() {
        history.clear();
        persist(historyFile, history);
    }

    private void persist(Path file, Object data) {
        try {
            Files.createDirectories(dir);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, mapper.writeValueAsString(data), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception ignore) {
            // persistence best-effort; callers already hold data in memory
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
