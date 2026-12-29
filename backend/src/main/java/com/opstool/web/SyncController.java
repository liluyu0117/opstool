package com.opstool.web;

import com.opstool.service.SyncService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/sync")
public class SyncController {

    private final SyncService syncService;

    public SyncController(SyncService syncService) {
        this.syncService = syncService;
    }

    @GetMapping("/config")
    public Map<String, Object> config() {
        return syncService.configView();
    }

    @PutMapping("/config")
    public Map<String, Object> saveConfig(@RequestBody Map<String, Object> body) {
        return syncService.saveConfig(body);
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return syncService.statusView();
    }

    @PostMapping("/test")
    public Map<String, Object> test(@RequestBody(required = false) Map<String, Object> body) {
        return syncService.test(body == null ? new LinkedHashMap<>() : body);
    }

    @PostMapping("/push")
    public Map<String, Object> push() {
        return syncService.push();
    }

    @PostMapping("/preview")
    public Map<String, Object> preview() {
        return syncService.preview();
    }

    @PostMapping("/restore")
    public Map<String, Object> restore() {
        return syncService.restore();
    }
}
