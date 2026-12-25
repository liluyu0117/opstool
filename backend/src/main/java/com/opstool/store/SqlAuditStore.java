package com.opstool.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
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
 * Append-only audit trail of every SQL statement executed by OpsTool (query page, SQL library, table data
 * browsing / edits, DDL, scripts, table designer). Stored in {@code <dataDir>/sql_audit.json}, newest first,
 * capped at {@link #MAX_RECORDS} entries. Persistence failures never break SQL execution.
 */
@Component
public class SqlAuditStore {

    public static final int MAX_RECORDS = 2000;

    private final ObjectMapper mapper = new ObjectMapper();
    private final Path dir = AppPaths.dataDir();
    private final Path file = dir.resolve("sql_audit.json");
    private final List<Map<String, Object>> records = new ArrayList<>();

    @PostConstruct
    public synchronized void load() {
        try {
            if (Files.exists(file)) {
                List<Map<String, Object>> loaded = mapper.readValue(
                        Files.readString(file, StandardCharsets.UTF_8),
                        new TypeReference<List<Map<String, Object>>>() {});
                records.clear();
                records.addAll(loaded);
                if (records.size() > MAX_RECORDS) {
                    records.subList(MAX_RECORDS, records.size()).clear();
                }
            }
        } catch (Exception e) {
            // a corrupt audit file must never prevent the app from starting
            records.clear();
        }
    }

    public synchronized void record(Map<String, Object> rec) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", UUID.randomUUID().toString());
        m.put("at", System.currentTimeMillis());
        for (Map.Entry<String, Object> e : rec.entrySet()) {
            if (!"id".equals(e.getKey()) && !"at".equals(e.getKey())) {
                m.put(e.getKey(), e.getValue());
            }
        }
        records.add(0, m);
        while (records.size() > MAX_RECORDS) {
            records.remove(records.size() - 1);
        }
        persist();
    }

    public synchronized Map<String, Object> list(int limit) {
        int n = Math.max(1, Math.min(limit <= 0 ? 500 : limit, MAX_RECORDS));
        List<Map<String, Object>> items = new ArrayList<>(records.subList(0, Math.min(n, records.size())));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", records.size());
        out.put("max", MAX_RECORDS);
        return out;
    }

    public synchronized void clear() {
        records.clear();
        persist();
    }

    private void persist() {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("sql_audit.json.tmp");
            Files.writeString(tmp, mapper.writeValueAsString(records), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception ignore) {
            // audit logging is best-effort and must not affect query execution
        }
    }
}
