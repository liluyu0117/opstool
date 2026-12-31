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

/** Client UI preferences synced with cloud backup: SSH quick commands, terminal font/theme. */
@Component
public class PrefsStore {

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = AppPaths.dataDir();
    private final Path file = dir.resolve("prefs.json");
    private final Map<String, Object> data = new LinkedHashMap<>();

    @PostConstruct
    public synchronized void load() {
        data.clear();
        data.put("values", new LinkedHashMap<String, Object>());
        data.put("updatedAt", 0L);
        try {
            if (Files.exists(file)) {
                Map<String, Object> loaded = mapper.readValue(Files.readString(file, StandardCharsets.UTF_8), new TypeReference<Map<String, Object>>() {});
                if (loaded != null) {
                    Object vals = loaded.get("values");
                    if (vals instanceof Map<?, ?> vm) {
                        Map<String, Object> copy = new LinkedHashMap<>();
                        for (Map.Entry<?, ?> e : vm.entrySet()) copy.put(String.valueOf(e.getKey()), e.getValue());
                        data.put("values", copy);
                    }
                    data.put("updatedAt", lng(loaded.get("updatedAt")));
                }
            }
        } catch (Exception ignore) {
            data.put("values", new LinkedHashMap<String, Object>());
            data.put("updatedAt", 0L);
        }
    }

    private static long lng(Object o) {
        try { return Long.parseLong(String.valueOf(o).trim()); } catch (Exception e) { return 0L; }
    }

    private synchronized void persist() {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("prefs.json.tmp");
            Files.writeString(tmp, mapper.writeValueAsString(data), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new ApiException("保存偏好设置失败: " + e.getMessage());
        }
    }

    public synchronized Map<String, Object> get() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> vals = new LinkedHashMap<>();
        if (data.get("values") instanceof Map<?, ?> vm) {
            for (Map.Entry<?, ?> e : vm.entrySet()) vals.put(String.valueOf(e.getKey()), e.getValue());
        }
        out.put("values", vals);
        out.put("updatedAt", lng(data.get("updatedAt")));
        return out;
    }

    public synchronized Map<String, Object> save(Map<String, Object> body) {
        Map<String, Object> vals = new LinkedHashMap<>();
        Object raw = body != null && body.containsKey("values") && body.get("values") instanceof Map<?, ?> vm ? vm : body;
        if (raw instanceof Map<?, ?> vm) {
            for (Map.Entry<?, ?> e : vm.entrySet()) {
                String k = String.valueOf(e.getKey());
                if ("values".equals(k) || "updatedAt".equals(k)) continue;
                vals.put(k, e.getValue());
            }
        }
        data.put("values", vals);
        data.put("updatedAt", System.currentTimeMillis());
        persist();
        return get();
    }

    public synchronized Map<String, Object> mergeFromRemote(Map<String, Object> remote) {
        Map<String, Object> report = new LinkedHashMap<>();
        long localAt = lng(data.get("updatedAt"));
        long remoteAt = lng(remote == null ? null : remote.get("updatedAt"));
        if (remoteAt > localAt && remote != null) {
            Object vals = remote.get("values");
            Map<String, Object> copy = new LinkedHashMap<>();
            if (vals instanceof Map<?, ?> vm) {
                for (Map.Entry<?, ?> e : vm.entrySet()) copy.put(String.valueOf(e.getKey()), e.getValue());
            }
            data.put("values", copy);
            data.put("updatedAt", remoteAt);
            persist();
            report.put("added", 0);
            report.put("updated", 1);
            report.put("keptLocal", 0);
            report.put("unchanged", 0);
            report.put("conflicts", new ArrayList<>());
        } else {
            boolean same;
            try { same = mapper.valueToTree(remote == null ? Map.of() : remote).equals(mapper.valueToTree(get())); } catch (Exception e) { same = false; }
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
                if (remoteAt <= localAt) conflicts.add("SSH 快捷命令 / 终端偏好（保留本地）");
                report.put("conflicts", conflicts);
            }
        }
        report.put("remoteUpdatedAt", remoteAt);
        report.put("localUpdatedAt", localAt);
        return report;
    }
}
