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
