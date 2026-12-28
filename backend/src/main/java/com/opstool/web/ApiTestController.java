package com.opstool.web;

import com.opstool.service.ApiTestService;
import com.opstool.store.ApiTestStore;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/api-tests")
public class ApiTestController {

    private final ApiTestStore store;
    private final ApiTestService service;

    public ApiTestController(ApiTestStore store, ApiTestService service) {
        this.store = store;
        this.service = service;
    }

    @GetMapping("/saved")
    public List<Map<String, Object>> list() {
        return store.listCases();
    }

    @PostMapping("/saved")
    public Map<String, Object> save(@RequestBody Map<String, Object> body) {
        return store.saveCase(body);
    }

    @PutMapping("/saved/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody Map<String, Object> body) {
        body.put("id", id);
        return store.saveCase(body);
    }

    @DeleteMapping("/saved/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        store.deleteCase(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    @PostMapping("/run")
    public Map<String, Object> run(@RequestBody Map<String, Object> body) {
        return service.run(body);
    }
}
