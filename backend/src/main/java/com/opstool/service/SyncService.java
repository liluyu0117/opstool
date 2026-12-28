package com.opstool.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.opstool.model.ConnectionConfig;
import com.opstool.model.NoteNode;
import com.opstool.store.ConnectionStore;
import com.opstool.store.NotesStore;
import com.opstool.store.PlanStore;
import com.opstool.store.SqlLibraryStore;
import com.opstool.util.AppPaths;
import com.opstool.util.ApiException;
import com.opstool.util.CryptoUtil;
import com.opstool.util.Errs;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cloud backup / restore through Nutstore (坚果云) WebDAV.
 * Modules synced: 云笔记 (notes.json), SQL 库 (sql_library.json), 连接信息 (connections.json + credential key).
 * Restore is always a merge (never deletes local-only data); newer records win by updated/updatedAt timestamp,
 * ties and local-newer records keep local data and are reported as conflicts.
 */
@Service
public class SyncService {

    private static final String DEFAULT_URL = "https://dav.jianguoyun.com/dav/";
    private static final String DEFAULT_DIR = "OpsTool";

    private final NotesStore notesStore;
    private final SqlLibraryStore sqlStore;
    private final ConnectionStore connStore;
    private final PlanStore planStore;
    private final MysqlService mysqlService;

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = AppPaths.dataDir();
    private final Path cfgFile = dir.resolve("sync.json");
    private final CryptoUtil crypto = new CryptoUtil(dir.resolve("secret.key"));
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private Map<String, Object> cfg = defaultCfg();

    public SyncService(NotesStore notesStore, SqlLibraryStore sqlStore, ConnectionStore connStore, PlanStore planStore, MysqlService mysqlService) {
        this.notesStore = notesStore;
        this.sqlStore = sqlStore;
        this.connStore = connStore;
        this.planStore = planStore;
        this.mysqlService = mysqlService;
    }

    private static Map<String, Object> defaultCfg() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("url", DEFAULT_URL);
        m.put("username", "");
        m.put("passwordEnc", "");
        m.put("remoteDir", DEFAULT_DIR);
        m.put("lastSyncAt", 0L);
        m.put("lastRestoreAt", 0L);
        return m;
    }

    @PostConstruct
    public synchronized void loadConfig() {
        try {
            if (Files.exists(cfgFile)) {
                Map<String, Object> saved = mapper.readValue(Files.readString(cfgFile, StandardCharsets.UTF_8),
                        new TypeReference<Map<String, Object>>() {});
                Map<String, Object> merged = defaultCfg();
                if (saved != null) {
                    merged.putAll(saved);
                }
                cfg = merged;
            } else {
                persistCfg();
            }
        } catch (Exception e) {
            cfg = defaultCfg();
        }
    }

    private void persistCfg() {
        try {
            if (!Files.exists(dir)) {
                Files.createDirectories(dir);
            }
            Path tmp = dir.resolve("sync.json.tmp");
            Files.writeString(tmp, mapper.writeValueAsString(cfg), StandardCharsets.UTF_8);
            Files.move(tmp, cfgFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new ApiException("保存同步配置失败: " + e.getMessage());
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static long num(Object o) {
        if (o instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(o));
        } catch (Exception e) {
            return 0L;
        }
    }

    // ==================== config ====================

    public synchronized Map<String, Object> configView() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("url", str(cfg.get("url")));
        out.put("username", str(cfg.get("username")));
        out.put("hasPassword", !str(cfg.get("passwordEnc")).isEmpty());
        out.put("remoteDir", str(cfg.get("remoteDir")));
        out.put("lastSyncAt", num(cfg.get("lastSyncAt")));
        out.put("lastRestoreAt", num(cfg.get("lastRestoreAt")));
        return out;
    }

    public synchronized Map<String, Object> saveConfig(Map<String, Object> body) {
        String url = str(body.get("url")).trim();
        if (url.isEmpty()) {
            throw new ApiException("请填写 WebDAV 地址（坚果云默认：https://dav.jianguoyun.com/dav/）");
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new ApiException("WebDAV 地址需以 http:// 或 https:// 开头");
        }
        if (!url.endsWith("/")) {
            url = url + "/";
        }
        String user = str(body.get("username")).trim();
        if (user.isEmpty()) {
            throw new ApiException("请填写坚果云账号（登录邮箱）");
        }
        cfg.put("url", url);
        cfg.put("username", user);
        String pwd = str(body.get("password"));
        if (!pwd.isEmpty()) {
            cfg.put("passwordEnc", crypto.encrypt(pwd));
        }
        String rd = str(body.get("remoteDir")).trim().replaceAll("^/+", "").replaceAll("/+$", "");
        cfg.put("remoteDir", rd.isEmpty() ? DEFAULT_DIR : rd);
        persistCfg();
        return configView();
    }

    // ==================== WebDAV helpers ====================

    private static class DavCtx {
        String url;
        String user;
        String pass;
        String remoteDir;
    }

    private synchronized DavCtx ctx() {
        DavCtx c = new DavCtx();
        c.url = str(cfg.get("url")).trim();
        c.user = str(cfg.get("username")).trim();
        String enc = str(cfg.get("passwordEnc"));
        c.remoteDir = str(cfg.get("remoteDir")).trim().replaceAll("^/+", "").replaceAll("/+$", "");
        if (c.url.isEmpty() || c.user.isEmpty() || enc.isEmpty()) {
            throw new ApiException("请先填写并保存坚果云 WebDAV 配置（账号与应用密码）");
        }
        if (!c.url.endsWith("/")) {
            c.url = c.url + "/";
        }
        if (c.remoteDir.isEmpty()) {
            c.remoteDir = DEFAULT_DIR;
        }
        try {
            c.pass = crypto.decrypt(enc);
        } catch (Exception e) {
            throw new ApiException("已保存的应用密码无法解密，请重新填写应用密码并保存");
        }
        return c;
    }

    private DavCtx testCtx(Map<String, Object> body) {
        DavCtx c = new DavCtx();
        Map<String, Object> saved = configView();
        c.url = body != null && body.get("url") != null && !str(body.get("url")).trim().isEmpty() ? str(body.get("url")).trim() : str(saved.get("url"));
        c.user = body != null && body.get("username") != null && !str(body.get("username")).trim().isEmpty() ? str(body.get("username")).trim() : str(saved.get("username"));
        c.remoteDir = body != null && body.get("remoteDir") != null && !str(body.get("remoteDir")).trim().isEmpty() ? str(body.get("remoteDir")).trim() : str(saved.get("remoteDir"));
        c.remoteDir = c.remoteDir.replaceAll("^/+", "").replaceAll("/+$", "");
        if (c.remoteDir.isEmpty()) {
            c.remoteDir = DEFAULT_DIR;
        }
        String pwd = body == null ? "" : str(body.get("password"));
        if (!pwd.isEmpty()) {
            c.pass = pwd;
        } else {
            try {
                c.pass = crypto.decrypt(str(cfg.get("passwordEnc")));
            } catch (Exception e) {
                c.pass = "";
            }
        }
        if (c.url.isEmpty()) {
            c.url = DEFAULT_URL;
        }
        if (!c.url.endsWith("/")) {
            c.url = c.url + "/";
        }
        if (c.user.isEmpty()) {
            throw new ApiException("请填写坚果云账号（登录邮箱）");
        }
        if (c.pass == null || c.pass.isEmpty()) {
            throw new ApiException("请填写坚果云应用密码");
        }
        return c;
    }

    private static String encSeg(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }

    private static URI fileUri(DavCtx c, String name) {
        StringBuilder sb = new StringBuilder(c.url);
        if (!c.remoteDir.isEmpty()) {
            for (String seg : c.remoteDir.split("/")) {
                if (!seg.isEmpty()) {
                    sb.append(encSeg(seg)).append('/');
                }
            }
        }
        sb.append(encSeg(name));
        return URI.create(sb.toString());
    }

    private static URI dirUri(DavCtx c, int upTo) {
        StringBuilder sb = new StringBuilder(c.url);
        String[] segs = c.remoteDir.split("/");
        for (int i = 0; i < upTo && i < segs.length; i++) {
            if (!segs[i].isEmpty()) {
                sb.append(encSeg(segs[i])).append('/');
            }
        }
        return URI.create(sb.toString());
    }

    private HttpResponse<String> send(DavCtx c, String method, URI uri, String body, Map<String, String> headers) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Basic " + Base64.getEncoder().encodeToString((c.user + ":" + c.pass).getBytes(StandardCharsets.UTF_8)));
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    b.header(e.getKey(), e.getValue());
                }
            }
            if (body == null) {
                b.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                b.header("Content-Type", "application/json; charset=utf-8");
                b.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            }
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException("WebDAV 请求被中断");
        } catch (Exception e) {
            String hint = Errs.networkHint(e);
            throw new ApiException("无法连接坚果云 WebDAV：" + (hint != null ? hint : Errs.message(e)), Errs.message(e));
        }
    }

    private ApiException davError(String action, HttpResponse<String> res) {
        int s = res.statusCode();
        String body = res.body() == null ? "" : res.body().trim();
        if (body.length() > 160) {
            body = body.substring(0, 160);
        }
        if (s == 401) {
            return new ApiException("坚果云 WebDAV 认证失败：请检查账号和应用密码（需使用坚果云「应用密码」，不是登录密码；在 坚果云 → 账户信息 → 安全选项 → 第三方应用管理 中添加应用）");
        }
        if (s == 403) {
            return new ApiException("坚果云 WebDAV 拒绝访问（403）" + (body.isEmpty() ? "" : "：" + body));
        }
        if (s == 404) {
            return new ApiException("WebDAV 路径不存在（404），请检查 WebDAV 地址是否正确");
        }
        if (s == 429) {
            return new ApiException("坚果云请求过于频繁（429），请稍后再试");
        }
        if (s == 507) {
            return new ApiException("坚果云空间不足（507），无法上传备份");
        }
        return new ApiException(action + "失败（HTTP " + s + "）" + (body.isEmpty() ? "" : "：" + body));
    }

    private void ensureRemoteDir(DavCtx c) {
        String[] segs = c.remoteDir.split("/");
        for (int i = 1; i <= segs.length; i++) {
            if (segs[i - 1].isEmpty()) {
                continue;
            }
            HttpResponse<String> res = send(c, "MKCOL", dirUri(c, i), null, null);
            int s = res.statusCode();
            if (s == 201 || s == 200 || s == 204 || s == 405 || s == 301 || s == 302) {
                continue;
            }
            if (s == 409) {
                continue; // parent may already exist asynchronously
            }
            throw davError("创建云盘目录", res);
        }
    }

    private void putFile(DavCtx c, String name, String content) {
        HttpResponse<String> res = send(c, "PUT", fileUri(c, name), content, null);
        int s = res.statusCode();
        if (s < 200 || s >= 300) {
            throw davError("上传 " + name, res);
        }
    }

    private String getFile(DavCtx c, String name) {
        HttpResponse<String> res = send(c, "GET", fileUri(c, name), null, null);
        int s = res.statusCode();
        if (s == 404) {
            return null;
        }
        if (s < 200 || s >= 300) {
            throw davError("下载 " + name, res);
        }
        return res.body();
    }

    // ==================== test / push / restore ====================

    public Map<String, Object> test(Map<String, Object> body) {
        DavCtx c = testCtx(body);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Depth", "0");
        HttpResponse<String> res = send(c, "PROPFIND", URI.create(c.url), null, headers);
        int s = res.statusCode();
        if (s != 207 && s != 200) {
            throw davError("连接测试", res);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("message", "坚果云 WebDAV 连接成功");
        out.put("remoteDir", c.remoteDir);
        out.put("url", c.url);
        return out;
    }

    public Map<String, Object> push() {
        DavCtx c = ctx();
        long now = System.currentTimeMillis();
        String notesJson;
        String sqlJson;
        String connJson;
        String planJson;
        Map<String, Object> planData = planStore.get();
        try {
            notesJson = mapper.writeValueAsString(notesStore.tree());
            sqlJson = mapper.writeValueAsString(sqlStore.listAll());
            connJson = mapper.writeValueAsString(connStore.snapshotForSync());
            planJson = mapper.writeValueAsString(planData);
        } catch (Exception e) {
            throw new ApiException("生成备份数据失败: " + e.getMessage());
        }
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("app", "OpsTool");
        manifest.put("version", "0.4.1");
        manifest.put("syncedAt", now);
        manifest.put("remoteDir", c.remoteDir);
        List<String> files = new ArrayList<>();
        files.add("notes.json");
        files.add("sql_library.json");
        files.add("connections.json");
        files.add("plan.json");
        manifest.put("files", files);
        String manifestJson;
        try {
            manifestJson = mapper.writeValueAsString(manifest);
        } catch (Exception e) {
            throw new ApiException("生成备份清单失败: " + e.getMessage());
        }
        ensureRemoteDir(c);
        putFile(c, "notes.json", notesJson);
        putFile(c, "sql_library.json", sqlJson);
        putFile(c, "connections.json", connJson);
        putFile(c, "plan.json", planJson);
        putFile(c, "manifest.json", manifestJson);
        synchronized (this) {
            cfg.put("lastSyncAt", now);
            persistCfg();
        }
        int todoCount = planData.get("todos") instanceof List<?> tl ? tl.size() : 0;
        int versionCount = planData.get("versions") instanceof List<?> vl ? vl.size() : 0;
        int backlogCount = planData.get("backlog") instanceof List<?> bl ? bl.size() : 0;
        int worklogCount = planData.get("worklogs") instanceof List<?> wl ? wl.size() : 0;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("syncedAt", now);
        out.put("remoteDir", c.remoteDir);
        out.put("files", files);
        out.put("notesCount", notesStore.tree().size());
        out.put("sqlCount", sqlStore.listAll().get("scripts") instanceof List<?> l ? l.size() : 0);
        out.put("connCount", connStore.list().size());
        out.put("todoCount", todoCount);
        out.put("versionCount", versionCount);
        out.put("backlogCount", backlogCount);
        out.put("worklogCount", worklogCount);
        out.put("planCount", todoCount + versionCount + backlogCount + worklogCount);
        return out;
    }

    /** 恢复前预览：下载云盘备份并与本地对比（不写入本地）。 */
    public Map<String, Object> preview() {
        DavCtx c = ctx();
        String manifestTxt = null;
        String notesTxt = null;
        String sqlTxt = null;
        String connTxt = null;
        String planTxt = null;
        List<String> warnings = new ArrayList<>();
        try {
            manifestTxt = getFile(c, "manifest.json");
        } catch (ApiException e) {
            warnings.add("读取备份清单失败：" + e.getMessage());
        }
        try {
            notesTxt = getFile(c, "notes.json");
        } catch (ApiException e) {
            warnings.add("下载云笔记失败：" + e.getMessage());
        }
        try {
            sqlTxt = getFile(c, "sql_library.json");
        } catch (ApiException e) {
            warnings.add("下载 SQL 库失败：" + e.getMessage());
        }
        try {
            connTxt = getFile(c, "connections.json");
        } catch (ApiException e) {
            warnings.add("下载连接信息失败：" + e.getMessage());
        }
        try {
            planTxt = getFile(c, "plan.json");
        } catch (ApiException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (!m.contains("不存在") && !m.contains("404") && !m.contains("未找到")) {
                warnings.add("下载日历/版本数据失败：" + m);
            }
        }
        if (notesTxt == null && sqlTxt == null && connTxt == null && planTxt == null) {
            String tip = warnings.isEmpty() ? "" : "（" + String.join("；", warnings) + "）";
            throw new ApiException("云盘目录「" + c.remoteDir + "」中没有找到备份数据，请先点击「同步到云盘」" + tip);
        }
        long remoteAt = 0;
        if (manifestTxt != null) {
            try {
                Map<String, Object> mf = mapper.readValue(manifestTxt, new TypeReference<Map<String, Object>>() {});
                remoteAt = num(mf.get("syncedAt"));
            } catch (Exception ignore) {
                // manifest optional
            }
        }
        Map<String, Object> report = new LinkedHashMap<>();
        if (notesTxt != null) {
            try {
                List<Map<String, Object>> remote = mapper.readValue(notesTxt, new TypeReference<List<Map<String, Object>>>() {});
                List<String> remoteNames = new ArrayList<>();
                for (Map<String, Object> n : remote) {
                    remoteNames.add(n.get("name") == null ? "未命名" : String.valueOf(n.get("name")));
                }
                List<String> localNames = new ArrayList<>();
                for (NoteNode n : notesStore.tree()) {
                    localNames.add(n.name == null ? "未命名" : n.name);
                }
                report.put("notes", diffSummary(remoteNames, localNames));
            } catch (Exception e) {
                warnings.add("云笔记数据解析失败：" + e.getMessage());
            }
        }
        if (sqlTxt != null) {
            try {
                Map<String, Object> remoteSql = mapper.readValue(sqlTxt, new TypeReference<Map<String, Object>>() {});
                report.put("sqlLibrary", diffSummary(scriptNames(remoteSql), scriptNames(sqlStore.listAll())));
            } catch (Exception e) {
                warnings.add("SQL 库数据解析失败：" + e.getMessage());
            }
        }
        if (connTxt != null) {
            try {
                Map<String, Object> remoteConn = mapper.readValue(connTxt, new TypeReference<Map<String, Object>>() {});
                List<String> remoteNames = new ArrayList<>();
                if (remoteConn.get("connections") instanceof List<?> list) {
                    for (Object o : list) {
                        if (o instanceof Map<?, ?> m) {
                            remoteNames.add(m.get("name") == null ? "未命名" : String.valueOf(m.get("name")));
                        }
                    }
                }
                List<String> localNames = new ArrayList<>();
                for (ConnectionConfig cc : connStore.list()) {
                    localNames.add(cc.name == null ? "未命名" : cc.name);
                }
                report.put("connections", diffSummary(remoteNames, localNames));
            } catch (Exception e) {
                warnings.add("连接信息解析失败：" + e.getMessage());
            }
        }
        if (planTxt != null) {
            try {
                Map<String, Object> remotePlan = mapper.readValue(planTxt, new TypeReference<Map<String, Object>>() {});
                Map<String, Object> localPlan = planStore.get();
                Map<String, Object> planDiff = diffSummary(planItemNames(remotePlan), planItemNames(localPlan));
                planDiff.put("remoteUpdatedAt", num(remotePlan.get("updatedAt")));
                planDiff.put("localUpdatedAt", num(localPlan.get("updatedAt")));
                report.put("plan", planDiff);
            } catch (Exception e) {
                warnings.add("日历/版本数据解析失败：" + e.getMessage());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("remoteSyncedAt", remoteAt);
        out.put("remoteDir", c.remoteDir);
        out.put("report", report);
        out.put("warnings", warnings);
        return out;
    }

    /** 日历/版本数据用于差异预览的条目名称列表（待办标题 / 版本名 / 需求池需求标题）。 */
    private static List<String> planItemNames(Map<String, Object> plan) {
        List<String> names = new ArrayList<>();
        if (plan == null) {
            return names;
        }
        if (plan.get("todos") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    names.add("待办 · " + (m.get("title") == null ? "未命名" : String.valueOf(m.get("title"))));
                }
            }
        }
        if (plan.get("versions") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    String vn = m.get("name") == null ? "未命名版本" : String.valueOf(m.get("name"));
                    names.add("版本 · " + vn);
                    if (m.get("requirements") instanceof List<?> rl) {
                        for (Object ro : rl) {
                            if (ro instanceof Map<?, ?> rm) {
                                names.add("需求 · " + vn + " / " + (rm.get("title") == null ? "未命名" : String.valueOf(rm.get("title"))));
                            }
                        }
                    }
                }
            }
        }
        if (plan.get("backlog") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    names.add("需求池 · " + (m.get("title") == null ? "未命名" : String.valueOf(m.get("title"))));
                }
            }
        }
        if (plan.get("worklogs") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    String content = m.get("content") == null ? "未命名" : String.valueOf(m.get("content"));
                    if (content.length() > 30) {
                        content = content.substring(0, 30) + "…";
                    }
                    names.add("工作记录 · " + content);
                }
            }
        }
        return names;
    }

    private static List<String> scriptNames(Map<String, Object> payload) {
        List<String> names = new ArrayList<>();
        if (payload != null && payload.get("scripts") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    names.add(m.get("name") == null ? "未命名脚本" : String.valueOf(m.get("name")));
                }
            }
        }
        return names;
    }

    private static Map<String, Object> diffSummary(List<String> remoteNames, List<String> localNames) {
        List<String> remoteOnly = new ArrayList<>();
        List<String> localOnly = new ArrayList<>();
        int same = 0;
        List<String> local = localNames == null ? new ArrayList<>() : localNames;
        List<String> remote = remoteNames == null ? new ArrayList<>() : remoteNames;
        for (String n : remote) {
            if (local.contains(n)) {
                same++;
            } else if (!remoteOnly.contains(n)) {
                remoteOnly.add(n);
            }
        }
        for (String n : local) {
            if (!remote.contains(n) && !localOnly.contains(n)) {
                localOnly.add(n);
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("remoteCount", remote.size());
        m.put("localCount", local.size());
        m.put("newFromRemote", remoteOnly.size());
        m.put("localOnly", localOnly.size());
        m.put("sameName", same);
        m.put("remoteOnlyNames", remoteOnly);
        m.put("localOnlyNames", localOnly);
        return m;
    }

    public Map<String, Object> restore() {
        DavCtx c = ctx();
        String manifestTxt = null;
        String notesTxt = null;
        String sqlTxt = null;
        String connTxt = null;
        String planTxt = null;
        List<String> warnings = new ArrayList<>();
        try {
            manifestTxt = getFile(c, "manifest.json");
        } catch (ApiException e) {
            warnings.add("读取备份清单失败：" + e.getMessage());
        }
        try {
            notesTxt = getFile(c, "notes.json");
        } catch (ApiException e) {
            warnings.add("下载云笔记失败：" + e.getMessage());
        }
        try {
            sqlTxt = getFile(c, "sql_library.json");
        } catch (ApiException e) {
            warnings.add("下载 SQL 库失败：" + e.getMessage());
        }
        try {
            connTxt = getFile(c, "connections.json");
        } catch (ApiException e) {
            warnings.add("下载连接信息失败：" + e.getMessage());
        }
        try {
            planTxt = getFile(c, "plan.json");
        } catch (ApiException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (!m.contains("不存在") && !m.contains("404") && !m.contains("未找到")) {
                warnings.add("下载日历/版本数据失败：" + m);
            }
        }
        if (notesTxt == null && sqlTxt == null && connTxt == null && planTxt == null) {
            String tip = warnings.isEmpty() ? "" : "（" + String.join("；", warnings) + "）";
            throw new ApiException("云盘目录「" + c.remoteDir + "」中没有找到备份数据，请先点击「同步到云盘」" + tip);
        }
        long remoteAt = 0;
        if (manifestTxt != null) {
            try {
                Map<String, Object> mf = mapper.readValue(manifestTxt, new TypeReference<Map<String, Object>>() {});
                remoteAt = num(mf.get("syncedAt"));
            } catch (Exception ignore) {
                // manifest optional
            }
        }
        String backupDir = backupLocal();
        Map<String, Object> report = new LinkedHashMap<>();
        if (notesTxt != null) {
            try {
                List<NoteNode> remoteNotes = mapper.readValue(notesTxt, new TypeReference<List<NoteNode>>() {});
                report.put("notes", notesStore.mergeFromRemote(remoteNotes));
            } catch (Exception e) {
                warnings.add("云笔记数据解析失败：" + e.getMessage());
            }
        }
        if (sqlTxt != null) {
            try {
                Map<String, Object> remoteSql = mapper.readValue(sqlTxt, new TypeReference<Map<String, Object>>() {});
                report.put("sqlLibrary", sqlStore.mergeFromRemote(remoteSql));
            } catch (Exception e) {
                warnings.add("SQL 库数据解析失败：" + e.getMessage());
            }
        }
        if (connTxt != null) {
            try {
                Map<String, Object> remoteConn = mapper.readValue(connTxt, new TypeReference<Map<String, Object>>() {});
                report.put("connections", connStore.mergeFromRemote(remoteConn));
                for (ConnectionConfig cc : connStore.list()) {
                    try {
                        mysqlService.evictConnection(cc.id);
                    } catch (Exception ignore) {
                        // pool eviction is best-effort
                    }
                }
            } catch (Exception e) {
                warnings.add("连接信息解析失败：" + e.getMessage());
            }
        }
        if (planTxt != null) {
            try {
                Map<String, Object> remotePlan = mapper.readValue(planTxt, new TypeReference<Map<String, Object>>() {});
                report.put("plan", planStore.mergeFromRemote(remotePlan));
            } catch (Exception e) {
                warnings.add("日历/版本数据解析失败：" + e.getMessage());
            }
        }
        long now = System.currentTimeMillis();
        synchronized (this) {
            cfg.put("lastRestoreAt", now);
            persistCfg();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("restoredAt", now);
        out.put("remoteSyncedAt", remoteAt);
        out.put("backupDir", backupDir);
        out.put("report", report);
        out.put("warnings", warnings);
        return out;
    }

    private String backupLocal() {
        try {
            String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            Path bdir = dir.resolve("backups").resolve("restore-" + ts);
            Files.createDirectories(bdir);
            for (String name : new String[]{"notes.json", "sql_library.json", "connections.json", "connection_groups.json", "sql_audit.json", "plan.json", "secret.key", "sync.json"}) {
                Path src = dir.resolve(name);
                if (Files.exists(src)) {
                    Files.copy(src, bdir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            return bdir.toString();
        } catch (Exception e) {
            throw new ApiException("恢复前备份本地数据失败: " + e.getMessage());
        }
    }
}
