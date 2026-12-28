package com.opstool.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.opstool.util.AppPaths;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 数据目录维护：
 *  - meta.json 保存 schemaVersion，为后续数据迁移预留入口（当前 schemaVersion = 1）
 *  - 每天首次启动自动备份关键 JSON 到 data/backups/auto-YYYYMMDD（保留最近 7 份）
 *  - 支持手动立即备份（data/backups/manual-YYYYMMDD-HHmmss）
 */
@Component
public class BackupService {

    public static final int SCHEMA_VERSION = 1;
    private static final int KEEP_AUTO = 7;

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = AppPaths.dataDir();
    private final Path metaFile = dir.resolve("meta.json");
    private final Path backupRoot = dir.resolve("backups");

    @PostConstruct
    public void init() {
        try {
            migrate();
        } catch (Exception ignore) {
            // never block startup
        }
        try {
            autoBackupDaily();
        } catch (Exception ignore) {
            // never block startup
        }
    }

    /** 读取/初始化 meta.json 并按版本执行迁移。 */
    public synchronized void migrate() throws Exception {
        Map<String, Object> meta = new LinkedHashMap<>();
        if (Files.exists(metaFile)) {
            try {
                meta = mapper.readValue(Files.readString(metaFile, StandardCharsets.UTF_8), new TypeReference<Map<String, Object>>() {});
            } catch (Exception ignore) {
                meta = new LinkedHashMap<>();
            }
        }
        int ver = 0;
        try {
            ver = Integer.parseInt(String.valueOf(meta.getOrDefault("schemaVersion", "0")));
        } catch (Exception ignore) {
            ver = 0;
        }
        boolean changed = false;
        if (!meta.containsKey("createdAt")) {
            meta.put("createdAt", System.currentTimeMillis());
            changed = true;
        }
        if (ver > SCHEMA_VERSION) {
            meta.put("schemaVersion", ver);
        } else if (ver < SCHEMA_VERSION) {
            // 预留：未来版本在这里按版本号逐级迁移数据文件（v1 仅记录版本）
            meta.put("schemaVersion", SCHEMA_VERSION);
            changed = true;
        }
        if (changed || !Files.exists(metaFile)) {
            Files.createDirectories(dir);
            Files.writeString(metaFile, mapper.writeValueAsString(meta), StandardCharsets.UTF_8);
        }
    }

    private void autoBackupDaily() throws Exception {
        String day = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        Path target = backupRoot.resolve("auto-" + day);
        if (Files.exists(target)) {
            pruneAuto();
            return;
        }
        createBackupDir(target);
        pruneAuto();
    }

    /** 手动立即备份。 */
    public synchronized Map<String, Object> createBackup() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            Path target = backupRoot.resolve("manual-" + stamp);
            int n = createBackupDir(target);
            out.put("ok", true);
            out.put("dir", target.toString());
            out.put("files", n);
            out.put("at", System.currentTimeMillis());
            return out;
        } catch (Exception e) {
            out.put("ok", false);
            out.put("error", "备份失败：" + e.getMessage());
            return out;
        }
    }

    /** 列出历史备份（新 → 旧）。 */
    public synchronized List<Map<String, Object>> listBackups() {
        List<Map<String, Object>> list = new ArrayList<>();
        if (!Files.isDirectory(backupRoot)) {
            return list;
        }
        try (Stream<Path> s = Files.list(backupRoot)) {
            List<Path> dirs = s.filter(Files::isDirectory).toList();
            List<Path> sorted = new ArrayList<>(dirs);
            sorted.sort(Comparator.comparingLong((Path p) -> {
                try {
                    return Files.getLastModifiedTime(p).toMillis();
                } catch (Exception e) {
                    return 0L;
                }
            }).reversed());
            for (Path p : sorted) {
                long files = 0;
                try (Stream<Path> fs = Files.list(p)) {
                    files = fs.filter(Files::isRegularFile).count();
                } catch (Exception ignore) {
                    // ignore
                }
                Map<String, Object> m = new LinkedHashMap<>();
                String name = p.getFileName().toString();
                m.put("name", name);
                m.put("auto", name.startsWith("auto-"));
                m.put("path", p.toString());
                m.put("files", files);
                long at = 0L;
                try {
                    at = Files.getLastModifiedTime(p).toMillis();
                } catch (Exception ignore) {
                    // ignore
                }
                m.put("at", at);
                list.add(m);
            }
        } catch (Exception ignore) {
            // ignore
        }
        return list;
    }

    private int createBackupDir(Path target) throws Exception {
        Files.createDirectories(target);
        int count = 0;
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> s = Files.list(dir)) {
            List<Path> files = s.filter(Files::isRegularFile).toList();
            for (Path f : files) {
                String name = f.getFileName().toString();
                if (name.endsWith(".json") || name.equals("secret.key")) {
                    Files.copy(f, target.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                    count++;
                }
            }
        }
        return count;
    }

    private void pruneAuto() {
        if (!Files.isDirectory(backupRoot)) {
            return;
        }
        try (Stream<Path> s = Files.list(backupRoot)) {
            List<Path> autos = s.filter(Files::isDirectory)
                    .filter((p) -> p.getFileName().toString().startsWith("auto-"))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .toList();
            for (int i = KEEP_AUTO; i < autos.size(); i++) {
                deleteRecursive(autos.get(i));
            }
        } catch (Exception ignore) {
            // ignore
        }
    }

    private static void deleteRecursive(Path p) {
        try (Stream<Path> s = Files.walk(p)) {
            s.sorted(Comparator.reverseOrder()).forEach((x) -> {
                try {
                    Files.deleteIfExists(x);
                } catch (Exception ignore) {
                    // ignore
                }
            });
        } catch (Exception ignore) {
            // ignore
        }
    }

    public Path backupRoot() {
        return backupRoot;
    }

    public static long nowMillis() {
        return LocalDateTime.now().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}
