package com.opstool.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.opstool.util.ApiException;
import com.opstool.util.AppPaths;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Lightweight scheduled task center: MySQL dump, SQL execution, SSH command and HTTP health check. */
@Service
public class ScheduledTaskService {

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = AppPaths.dataDir();
    private final Path file = dir.resolve("tasks.json");
    private final Path outDir = dir.resolve("backups").resolve("scheduled");
    private final MysqlService mysqlService;
    private final SshAdminService sshAdmin;
    private final List<Map<String, Object>> tasks = new ArrayList<>();
    private ScheduledExecutorService exec;

    public ScheduledTaskService(MysqlService mysqlService, SshAdminService sshAdmin) {
        this.mysqlService = mysqlService;
        this.sshAdmin = sshAdmin;
    }

    @PostConstruct
    public synchronized void load() {
        try {
            if (Files.exists(file)) {
                List<Map<String, Object>> loaded = mapper.readValue(Files.readString(file, StandardCharsets.UTF_8), new TypeReference<List<Map<String, Object>>>() {});
                tasks.clear();
                if (loaded != null) tasks.addAll(loaded);
            }
        } catch (Exception ignore) { tasks.clear(); }
        exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "opstool-task-center");
            t.setDaemon(true);
            return t;
        });
        exec.scheduleWithFixedDelay(this::tick, 15, 20, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void stop() {
        if (exec != null) exec.shutdownNow();
    }

    private void persist() {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("tasks.json.tmp");
            Files.writeString(tmp, mapper.writeValueAsString(tasks), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception ignore) { /* best-effort */ }
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    private static long lng(Object o) { try { return Long.parseLong(str(o).trim()); } catch (Exception e) { return 0L; } }

    private void tick() {
        long now = System.currentTimeMillis();
        List<Map<String, Object>> snapshot;
        synchronized (this) { snapshot = new ArrayList<>(tasks); }
        for (Map<String, Object> t : snapshot) {
            if (!Boolean.TRUE.equals(t.get("enabled")) && !"true".equalsIgnoreCase(str(t.get("enabled")))) continue;
            long interval = Math.max(1, lng(t.get("intervalMin"))) * 60000L;
            long last = lng(t.get("lastRunAt"));
            if (now - last >= interval) {
                try { runTask(str(t.get("id"))); } catch (Exception ignore) { /* recorded inside */ }
            }
        }
    }

    public synchronized List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> t : tasks) out.add(new LinkedHashMap<>(t));
        return out;
    }

    public synchronized Map<String, Object> save(Map<String, Object> body) {
        String id = str(body.get("id")).trim();
        String name = str(body.get("name")).trim();
        if (name.isEmpty()) name = "定时任务";
        String type = str(body.get("type")).trim();
        if (!List.of("mysql-dump", "mysql-sql", "ssh-exec").contains(type)) throw new ApiException("不支持的任务类型: " + type);
        int interval = (int) Math.max(1, Math.min(1440, lng(body.get("intervalMin")) == 0 ? 60 : lng(body.get("intervalMin"))));
        Map<String, Object> t = null;
        for (Map<String, Object> x : tasks) if (id.equals(str(x.get("id")))) { t = x; break; }
        if (t == null) {
            t = new LinkedHashMap<>();
            t.put("id", UUID.randomUUID().toString());
            t.put("createdAt", System.currentTimeMillis());
            t.put("lastRunAt", 0L);
            t.put("lastStatus", "");
            t.put("lastMessage", "");
            tasks.add(t);
        }
        t.put("name", name);
        t.put("type", type);
        t.put("intervalMin", interval);
        t.put("enabled", !Boolean.FALSE.equals(body.get("enabled")));
        Map<String, Object> cfg = new LinkedHashMap<>();
        Object c = body.get("config");
        if (c instanceof Map<?, ?> cm) {
            for (Map.Entry<?, ?> e : cm.entrySet()) cfg.put(String.valueOf(e.getKey()), e.getValue());
        }
        t.put("config", cfg);
        persist();
        return new LinkedHashMap<>(t);
    }

    public synchronized void delete(String id) {
        tasks.removeIf(t -> id.equals(str(t.get("id"))));
        persist();
    }

    public Map<String, Object> runTask(String id) {
        Map<String, Object> task;
        synchronized (this) {
            task = null;
            for (Map<String, Object> t : tasks) if (id.equals(str(t.get("id")))) { task = t; break; }
            if (task == null) throw new ApiException("任务不存在");
            task = new LinkedHashMap<>(task);
        }
        String type = str(task.get("type"));
        Map<String, Object> cfg = task.get("config") instanceof Map<?, ?> cm ? new LinkedHashMap<>() {{ for (Map.Entry<?, ?> e : cm.entrySet()) put(String.valueOf(e.getKey()), e.getValue()); }} : new LinkedHashMap<>();
        boolean ok = false;
        String message = "";
        long t0 = System.currentTimeMillis();
        try {
            if ("mysql-dump".equals(type)) {
                Map<String, Object> res = mysqlService.dump(str(cfg.get("connId")), str(cfg.get("database")), "", str(cfg.get("mode")));
                Files.createDirectories(outDir);
                String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
                String fname = str(res.get("filename"));
                if (fname.isEmpty()) fname = "dump-" + stamp + ".sql";
                Path target = outDir.resolve(fname);
                Files.write(target, str(res.get("content")).getBytes(StandardCharsets.UTF_8));
                ok = true;
                message = "已导出 " + target.getFileName();
            } else if ("mysql-sql".equals(type)) {
                Map<String, Object> res = mysqlService.execute(str(cfg.get("connId")), str(cfg.get("database")), str(cfg.get("sql")), "定时任务");
                ok = true;
                message = "执行成功，耗时 " + res.get("elapsedMs") + " ms";
            } else if ("ssh-exec".equals(type)) {
                SshAdminService.ExecResult r = sshAdmin.execResult(str(cfg.get("connId")), str(cfg.get("command")), 60000);
                ok = r.exitCode == 0;
                String txt = r.stdout == null ? "" : r.stdout.trim();
                message = txt.length() > 300 ? txt.substring(0, 300) + "…" : (txt.isEmpty() ? "退出码 " + r.exitCode : txt);
            }
        } catch (Exception e) {
            message = e.getMessage() == null ? e.toString() : e.getMessage();
            ok = false;
        }
        long now = System.currentTimeMillis();
        synchronized (this) {
            for (Map<String, Object> t : tasks) {
                if (id.equals(str(t.get("id")))) {
                    t.put("lastRunAt", now);
                    t.put("lastStatus", ok ? "ok" : "error");
                    t.put("lastMessage", message);
                    t.put("lastElapsedMs", now - t0);
                    break;
                }
            }
            persist();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", ok);
        out.put("message", message);
        out.put("elapsedMs", now - t0);
        return out;
    }
}
