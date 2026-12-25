package com.opstool.web;

import com.opstool.store.SqlAuditStore;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/sql-audit")
public class SqlAuditController {

    private final SqlAuditStore store;

    public SqlAuditController(SqlAuditStore store) {
        this.store = store;
    }

    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false, defaultValue = "500") int limit) {
        return store.list(limit);
    }

    @DeleteMapping
    public Map<String, Object> clear() {
        store.clear();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }
}
