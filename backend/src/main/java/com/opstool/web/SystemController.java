package com.opstool.web;

import com.opstool.service.BackupService;
import com.opstool.util.AppPaths;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.management.ManagementFactory;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/system")
public class SystemController {

    @Value("${opstool.version:0.4.0}")
    private String appVersion;

    private final BackupService backupService;

    public SystemController(BackupService backupService) {
        this.backupService = backupService;
    }

    @GetMapping("/paths")
    public Map<String, Object> paths() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dataDir", AppPaths.dataDir().toString());
        out.put("legacyDir", Paths.get(System.getProperty("user.home"), ".opstool").toAbsolutePath().toString());
        return out;
    }

    @GetMapping("/info")
    public Map<String, Object> info() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", "OpsTool");
        out.put("version", appVersion);
        out.put("java", System.getProperty("java.version"));
        out.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version") + " (" + System.getProperty("os.arch") + ")");
        out.put("dataDir", AppPaths.dataDir().toString());
        out.put("startedAt", ManagementFactory.getRuntimeMXBean().getStartTime());
        return out;
    }

    @GetMapping("/backups")
    public List<Map<String, Object>> backups() {
        return backupService.listBackups();
    }

    @PostMapping("/backup")
    public Map<String, Object> backup() {
        return backupService.createBackup();
    }
}
