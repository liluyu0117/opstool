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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 接口测试用例存储：{@code <dataDir>/api_tests.json}。
 * 结构：{ cases: [{ id, name, suite, request, assertions, extracts, createdAt, updatedAt }] }。
 */
@Component
public class ApiTestStore {

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = AppPaths.dataDir();
    private final Path file = dir.resolve("api_tests.json");
    private final List<Map<String, Object>> cases = new ArrayList<>();

    @PostConstruct
    public synchronized void load() {
        cases.clear();
        try {
            if (Files.exists(file)) {
                Map<String, Object> loaded = mapper.readValue(Files.readString(file, StandardCharsets.UTF_8),
                        new TypeReference<Map<String, Object>>() {});
                if (loaded != null && loaded.get("cases") instanceof List<?> list) {
                    for (Object o : list) {
                        if (o instanceof Map<?, ?> m && m.get("id") != null) {
                            Map<String, Object> copy = new LinkedHashMap<>();
                            for (Map.Entry<?, ?> e : m.entrySet()) {
                                copy.put(String.valueOf(e.getKey()), e.getValue());
                            }
                            cases.add(copy);
                        }
                    }
                }
            }
        } catch (Exception ignore) {
            cases.clear();
        }
    }

    public synchronized List<Map<String, Object>> listCases() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : cases) {
            out.add(new LinkedHashMap<>(c));
        }
        return out;
    }

    public synchronized Map<String, Object> saveCase(Map<String, Object> body) {
        if (body == null) {
            body = new LinkedHashMap<>();
        }
        String id = str(body.get("id")).trim();
        String name = str(body.get("name")).trim();
        if (name.isEmpty()) {
            name = "未命名用例";
        }
        String suite = str(body.get("suite")).trim();
        if (suite.isEmpty()) {
            suite = "默认用例集";
        }
        Map<String, Object> req = body.get("request") instanceof Map<?, ?> rm ? stringKeyMap(rm) : new LinkedHashMap<>();
        List<Object> assertions = body.get("assertions") instanceof List<?> al ? new ArrayList<>(al) : new ArrayList<>();
        List<Object> extracts = body.get("extracts") instanceof List<?> el ? new ArrayList<>(el) : new ArrayList<>();
        long now = System.currentTimeMillis();
        Map<String, Object> item = null;
        if (!id.isEmpty()) {
            for (Map<String, Object> c : cases) {
                if (id.equals(str(c.get("id")))) {
                    item = c;
                    break;
                }
            }
        }
        if (item == null) {
            item = new LinkedHashMap<>();
            item.put("id", id.isEmpty() ? UUID.randomUUID().toString() : id);
            item.put("createdAt", now);
            cases.add(0, item);
        }
        item.put("name", name);
        item.put("suite", suite);
        item.put("request", req);
        item.put("assertions", assertions);
        item.put("extracts", extracts);
        item.put("updatedAt", now);
        persist();
        return new LinkedHashMap<>(item);
    }

    public synchronized void deleteCase(String id) {
        cases.removeIf(c -> id.equals(str(c.get("id"))));
        persist();
    }

    private void persist() {
        try {
            Files.createDirectories(dir);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("cases", cases);
            Files.writeString(file, mapper.writeValueAsString(data), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new ApiException("保存测试用例失败：" + e.getMessage());
        }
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
