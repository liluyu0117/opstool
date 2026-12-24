package com.opstool.web;

import com.opstool.store.SqlLibraryStore;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/sql-library")
public class SqlLibraryController {

    private final SqlLibraryStore store;

    public SqlLibraryController(SqlLibraryStore store) {
        this.store = store;
    }

    @GetMapping
    public Map<String, Object> list() {
        return store.listAll();
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable String id) {
        return store.get(id);
    }

    @PostMapping
    public Map<String, Object> create(@RequestBody Map<String, Object> body) {
        return store.create(body);
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody Map<String, Object> body) {
        return store.update(id, body);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        store.delete(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    @PostMapping("/{id}/executions")
    public Map<String, Object> addExecution(@PathVariable String id, @RequestBody Map<String, Object> body) {
        return store.addExecution(id, body);
    }

    @PostMapping("/import")
    public Map<String, Object> importItems(@RequestBody Map<String, Object> body) {
        return store.importItems(body);
    }
}
