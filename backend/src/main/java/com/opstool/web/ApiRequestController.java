package com.opstool.web;

import com.opstool.service.ApiRequestService;
import com.opstool.store.ApiRequestStore;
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
@RequestMapping("/api/api-request")
public class ApiRequestController {

    private final ApiRequestService service;
    private final ApiRequestStore store;

    public ApiRequestController(ApiRequestService service, ApiRequestStore store) {
        this.service = service;
        this.store = store;
    }

    @PostMapping("/send")
    public Map<String, Object> send(@RequestBody Map<String, Object> body) {
        return service.send(body);
    }

    @GetMapping("/saved")
    public Map<String, Object> listSaved() {
        return store.listSaved();
    }

    @PostMapping("/saved")
    public Map<String, Object> save(@RequestBody Map<String, Object> body) {
        return store.saveItem(body);
    }

    @PutMapping("/saved/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody Map<String, Object> body) {
        body.put("id", id);
        return store.saveItem(body);
    }

    @DeleteMapping("/saved/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        store.deleteItem(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    @PostMapping("/import")
    public Map<String, Object> importItems(@RequestBody Map<String, Object> body) {
        return store.importItems(body);
    }

    @PostMapping("/fetch-url")
    public Map<String, Object> fetchUrl(@RequestBody Map<String, Object> body) {
        return service.fetchUrl(body == null || body.get("url") == null ? "" : String.valueOf(body.get("url")));
    }

    @PostMapping("/groups")
    public Map<String, Object> addGroup(@RequestBody Map<String, Object> body) {
        return store.addGroup(body.get("name") == null ? "" : String.valueOf(body.get("name")));
    }

    @PutMapping("/groups/{name}")
    public Map<String, Object> renameGroup(@PathVariable String name, @RequestBody Map<String, Object> body) {
        return store.renameGroup(name, body.get("name") == null ? "" : String.valueOf(body.get("name")));
    }

    @DeleteMapping("/groups/{name}")
    public Map<String, Object> deleteGroup(@PathVariable String name) {
        return store.deleteGroup(name);
    }

    @GetMapping("/history")
    public List<Map<String, Object>> history() {
        return store.listHistory();
    }

    @DeleteMapping("/history")
    public Map<String, Object> clearHistory() {
        store.clearHistory();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    @DeleteMapping("/history/{id}")
    public Map<String, Object> deleteHistory(@PathVariable String id) {
        store.deleteHistory(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }
}
