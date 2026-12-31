package com.opstool.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.opstool.model.ConnectionConfig;
import com.opstool.model.ConnectionInput;
import com.opstool.model.ConnectionView;
import com.opstool.util.AppPaths;
import com.opstool.util.ApiException;
import com.opstool.util.CryptoUtil;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * JSON-file backed store for connection profiles (~/.opstool/connections.json).
 */
@Component
public class ConnectionStore {

    private static final Set<String> TYPES = Set.of("SSH", "MYSQL", "REDIS");

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = AppPaths.dataDir();
    private final Path file = dir.resolve("connections.json");
    private final Path groupFile = dir.resolve("connection_groups.json");
    private final CryptoUtil crypto = new CryptoUtil(dir.resolve("secret.key"));
    private final List<ConnectionConfig> connections = new ArrayList<>();
    private final List<Map<String, Object>> groups = new ArrayList<>();

    @PostConstruct
    public synchronized void load() {
        try {
            if (Files.exists(file)) {
                List<ConnectionConfig> loaded = mapper.readValue(
                        Files.readString(file, StandardCharsets.UTF_8),
                        new TypeReference<List<ConnectionConfig>>() {});
                connections.clear();
                connections.addAll(loaded);
                for (ConnectionConfig c : connections) {
                    if (c.groupId == null) c.groupId = "";
                    if (c.authType == null || c.authType.isEmpty()) c.authType = "password";
                    if (c.privateKey == null) c.privateKey = "";
                    if (c.keyPassEnc == null) c.keyPassEnc = "";
                    if (c.sslMode == null) c.sslMode = "";
                    if (c.sslCa == null) c.sslCa = "";
                    if (c.sslCert == null) c.sslCert = "";
                    if (c.sslKey == null) c.sslKey = "";
                    if (c.proxyUrl == null) c.proxyUrl = "";
                    if (c.sentinelMaster == null) c.sentinelMaster = "";
        if (c.jumpChain == null) c.jumpChain = "";
                    if (c.jumpChain == null) c.jumpChain = "";
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to read connections file: " + e.getMessage(), e);
        }
        try {
            if (Files.exists(groupFile)) {
                List<Map<String, Object>> loadedGroups = mapper.readValue(
                        Files.readString(groupFile, StandardCharsets.UTF_8),
                        new TypeReference<List<Map<String, Object>>>() {});
                groups.clear();
                for (Map<String, Object> g : loadedGroups) {
                    if (g != null && !str(g.get("id")).trim().isEmpty() && !str(g.get("name")).trim().isEmpty()) {
                        g.put("id", str(g.get("id")).trim());
                        g.put("name", str(g.get("name")).trim());
                        groups.add(g);
                    }
                }
            }
        } catch (Exception ignore) {
            // a corrupt groups file must not prevent connections from loading
            groups.clear();
        }
    }

    // ---------- connection groups (folders) ----------
    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static long lng(Object o) {
        try {
            return Long.parseLong(String.valueOf(o));
        } catch (Exception e) {
            return 0L;
        }
    }

    private Map<String, Object> findGroup(String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        for (Map<String, Object> g : groups) {
            if (id.equals(str(g.get("id")))) {
                return g;
            }
        }
        return null;
    }

    public synchronized List<Map<String, Object>> listGroups() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> g : groups) {
            out.add(new LinkedHashMap<>(g));
        }
        return out;
    }

    public synchronized Map<String, Object> createGroup(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            throw new ApiException("分组名称不能为空");
        }
        if (n.length() > 40) {
            n = n.substring(0, 40);
        }
        for (Map<String, Object> g : groups) {
            if (n.equals(str(g.get("name")))) {
                throw new ApiException("分组已存在: " + n);
            }
        }
        long now = System.currentTimeMillis();
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("id", UUID.randomUUID().toString());
        g.put("name", n);
        g.put("createdAt", now);
        g.put("updatedAt", now);
        groups.add(g);
        persistGroups();
        return new LinkedHashMap<>(g);
    }

    public synchronized Map<String, Object> renameGroup(String id, String name) {
        Map<String, Object> g = findGroup(id);
        if (g == null) {
            throw new ApiException("分组不存在");
        }
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            throw new ApiException("分组名称不能为空");
        }
        if (n.length() > 40) {
            n = n.substring(0, 40);
        }
        for (Map<String, Object> o : groups) {
            if (o != g && n.equals(str(o.get("name")))) {
                throw new ApiException("分组已存在: " + n);
            }
        }
        g.put("name", n);
        g.put("updatedAt", System.currentTimeMillis());
        persistGroups();
        return new LinkedHashMap<>(g);
    }

    public synchronized void deleteGroup(String id) {
        Map<String, Object> g = findGroup(id);
        if (g == null) {
            throw new ApiException("分组不存在");
        }
        groups.remove(g);
        boolean changed = false;
        long now = System.currentTimeMillis();
        for (ConnectionConfig c : connections) {
            if (id.equals(c.groupId)) {
                c.groupId = "";
                c.updatedAt = now;
                changed = true;
            }
        }
        persistGroups();
        if (changed) {
            persist();
        }
    }

    public synchronized ConnectionConfig setConnectionGroup(String connId, String groupId) {
        ConnectionConfig c = get(connId);
        if (c == null) {
            throw new ApiException("连接不存在");
        }
        String gid = groupId == null ? "" : groupId.trim();
        if (!gid.isEmpty() && findGroup(gid) == null) {
            throw new ApiException("分组不存在");
        }
        c.groupId = gid;
        c.updatedAt = System.currentTimeMillis();
        persist();
        return c;
    }

    private void persistGroups() {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("connection_groups.json.tmp");
            Files.writeString(tmp, mapper.writeValueAsString(groups), StandardCharsets.UTF_8);
            Files.move(tmp, groupFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to save connection groups: " + e.getMessage(), e);
        }
    }

    public synchronized List<ConnectionConfig> list() {
        return new ArrayList<>(connections);
    }

    public synchronized ConnectionConfig get(String id) {
        for (ConnectionConfig c : connections) {
            if (c.id.equals(id)) {
                return c;
            }
        }
        return null;
    }

    public synchronized ConnectionConfig create(ConnectionInput in) {
        ConnectionConfig c = new ConnectionConfig();
        c.id = UUID.randomUUID().toString();
        c.createdAt = System.currentTimeMillis();
        c.updatedAt = c.createdAt;
        apply(c, in, true);
        connections.add(c);
        persist();
        return c;
    }

    public synchronized ConnectionConfig update(String id, ConnectionInput in) {
        ConnectionConfig c = get(id);
        if (c == null) {
            throw new ApiException("连接不存在");
        }
        apply(c, in, false);
        c.updatedAt = System.currentTimeMillis();
        persist();
        return c;
    }

    public synchronized void delete(String id) {
        ConnectionConfig c = get(id);
        if (c == null) {
            throw new ApiException("连接不存在");
        }
        connections.remove(c);
        // clear dangling tunnel references
        for (ConnectionConfig other : connections) {
            if (id.equals(other.sshTunnelId)) {
                other.sshTunnelId = "";
            }
        }
        persist();
    }

    public String password(ConnectionConfig c) {
        return crypto.decrypt(c.passwordEnc);
    }

    public String decryptPassword(String passwordEnc) {
        return crypto.decrypt(passwordEnc);
    }

    public synchronized String tunnelName(String tunnelId) {
        if (tunnelId == null || tunnelId.isEmpty()) {
            return null;
        }
        ConnectionConfig t = get(tunnelId);
        return t == null ? null : t.name;
    }

    private void apply(ConnectionConfig c, ConnectionInput in, boolean creating) {
        if (in == null) {
            throw new ApiException("请求体不能为空");
        }
        String type = in.type == null ? "" : in.type.trim().toUpperCase();
        if (!TYPES.contains(type)) {
            throw new ApiException("不支持的连接类型: " + in.type);
        }
        if (isBlank(in.name)) {
            throw new ApiException("连接名称不能为空");
        }
        if (isBlank(in.host)) {
            throw new ApiException("主机地址不能为空");
        }
        c.type = type;
        c.name = in.name.trim();
        c.host = in.host.trim();
        c.port = (in.port == null || in.port <= 0) ? defaultPort(type) : in.port;
        c.username = in.username == null ? "" : in.username.trim();
        if (!"REDIS".equals(type) && c.username.isEmpty()) {
            throw new ApiException("用户名不能为空");
        }
        c.database = in.database == null ? "" : in.database.trim();
        String tunnelId = in.sshTunnelId == null ? "" : in.sshTunnelId.trim();
        if (!tunnelId.isEmpty()) {
            if ("SSH".equals(type)) {
                tunnelId = "";
            } else {
                ConnectionConfig t = get(tunnelId);
                if (t == null || !"SSH".equals(t.type)) {
                    throw new ApiException("所选跳板机不存在或不是 SSH 连接");
                }
            }
        }
        c.sshTunnelId = tunnelId;
        if (in.groupId != null) {
            String gid = in.groupId.trim();
            if (gid.isEmpty() || findGroup(gid) != null) {
                c.groupId = gid;
            }
        }

        boolean passwordProvided = in.password != null && !in.password.isEmpty();
        if (creating || passwordProvided) {
            c.passwordEnc = crypto.encrypt(in.password == null ? "" : in.password);
        }
        if (in.authType != null) c.authType = "key".equalsIgnoreCase(in.authType.trim()) ? "key" : "password";
        if (in.privateKey != null) c.privateKey = in.privateKey.trim();
        if (in.keyPass != null && !in.keyPass.isEmpty()) c.keyPassEnc = crypto.encrypt(in.keyPass);
        if (in.sslMode != null) c.sslMode = in.sslMode.trim();
        if (in.sslCa != null) c.sslCa = in.sslCa.trim();
        if (in.sslCert != null) c.sslCert = in.sslCert.trim();
        if (in.sslKey != null) c.sslKey = in.sslKey.trim();
        if (in.proxyUrl != null) c.proxyUrl = in.proxyUrl.trim();
        if (in.sentinelMaster != null) c.sentinelMaster = in.sentinelMaster.trim();
        if (in.jumpChain != null) c.jumpChain = in.jumpChain.trim();
        if (c.authType == null) c.authType = "password";
        if (c.privateKey == null) c.privateKey = "";
        if (c.keyPassEnc == null) c.keyPassEnc = "";
        if (c.sslMode == null) c.sslMode = "";
        if (c.sslCa == null) c.sslCa = "";
        if (c.sslCert == null) c.sslCert = "";
        if (c.sslKey == null) c.sslKey = "";
        if (c.proxyUrl == null) c.proxyUrl = "";
        if (c.sentinelMaster == null) c.sentinelMaster = "";
    }

    public synchronized String keyPass(ConnectionConfig c) {
        try {
            String enc = c == null || c.keyPassEnc == null ? "" : c.keyPassEnc;
            return enc.isEmpty() ? "" : crypto.decrypt(enc);
        } catch (Exception e) {
            return "";
        }
    }

    private static int defaultPort(String type) {
        return switch (type) {
            case "SSH" -> 22;
            case "MYSQL" -> 3306;
            case "REDIS" -> 6379;
            default -> 0;
        };
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private void persist() {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("connections.json.tmp");
            Files.writeString(tmp, mapper.writeValueAsString(connections), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to save connections file: " + e.getMessage(), e);
        }
    }

    /** Snapshot for cloud sync: includes encrypted-credential key so another device can re-encrypt passwords. */
    public synchronized Map<String, Object> snapshotForSync() {
        Map<String, Object> out = new LinkedHashMap<>();
        String key = "";
        try {
            Path kf = dir.resolve("secret.key");
            if (Files.exists(kf)) {
                key = Files.readString(kf, StandardCharsets.UTF_8).trim();
            }
        } catch (Exception ignore) {
            // keep empty
        }
        out.put("key", key);
        out.put("connections", mapper.convertValue(connections, new TypeReference<List<Map<String, Object>>>() {}));
        List<Map<String, Object>> gs = new ArrayList<>();
        for (Map<String, Object> g : groups) {
            gs.add(new LinkedHashMap<>(g));
        }
        out.put("groups", gs);
        return out;
    }

    /**
     * Merge cloud connections into local ones (never deletes local-only connections).
     * Same id: newer updatedAt wins; local newer keeps local (but fills missing password); equal timestamp keeps local.
     * Remote passwords are re-encrypted with this device's local key.
     */
    public synchronized Map<String, Object> mergeFromRemote(Map<String, Object> payload) {
        int added = 0;
        int updated = 0;
        int keptLocal = 0;
        int unchanged = 0;
        int warnings = 0;
        List<String> conflicts = new ArrayList<>();
        List<ConnectionConfig> remote = new ArrayList<>();
        String remoteKey = "";
        boolean remoteHasGroups = false;
        List<Map<String, Object>> remoteGroups = new ArrayList<>();
        try {
            if (payload != null && payload.get("connections") instanceof List<?> list) {
                for (Object o : list) {
                    remote.add(mapper.convertValue(o, ConnectionConfig.class));
                }
                remoteKey = payload.get("key") == null ? "" : String.valueOf(payload.get("key"));
            }
            if (payload != null && payload.get("groups") instanceof List<?> glist) {
                remoteHasGroups = true;
                for (Object o : glist) {
                    if (o instanceof Map<?, ?> gm) {
                        Map<String, Object> g = new LinkedHashMap<>();
                        for (Map.Entry<?, ?> e : gm.entrySet()) {
                            g.put(String.valueOf(e.getKey()), e.getValue());
                        }
                        String gid = str(g.get("id")).trim();
                        String gname = str(g.get("name")).trim();
                        if (gid.isEmpty() || gname.isEmpty()) {
                            continue;
                        }
                        g.put("id", gid);
                        g.put("name", gname);
                        remoteGroups.add(g);
                    }
                }
            }
        } catch (Exception e) {
            throw new ApiException("云盘连接数据格式错误: " + e.getMessage());
        }
        // merge groups first so connection groupId references resolve below
        int groupsAdded = 0;
        int groupsUpdated = 0;
        boolean groupsChanged = false;
        for (Map<String, Object> rg : remoteGroups) {
            String gid = str(rg.get("id"));
            long rTime = Math.max(lng(rg.get("updatedAt")), lng(rg.get("createdAt")));
            Map<String, Object> lg = findGroup(gid);
            if (lg == null) {
                Map<String, Object> ng = new LinkedHashMap<>();
                ng.put("id", gid);
                ng.put("name", str(rg.get("name")));
                ng.put("createdAt", lng(rg.get("createdAt")) > 0 ? lng(rg.get("createdAt")) : System.currentTimeMillis());
                ng.put("updatedAt", rTime > 0 ? rTime : System.currentTimeMillis());
                groups.add(ng);
                groupsAdded++;
                groupsChanged = true;
            } else {
                long lTime = Math.max(lng(lg.get("updatedAt")), lng(lg.get("createdAt")));
                if (rTime > lTime && !Objects.equals(str(lg.get("name")), str(rg.get("name")))) {
                    lg.put("name", str(rg.get("name")));
                    lg.put("updatedAt", rTime);
                    groupsUpdated++;
                    groupsChanged = true;
                }
            }
        }
        if (groupsChanged) {
            persistGroups();
        }
        CryptoUtil remoteCrypto = CryptoUtil.fromBase64(remoteKey);
        for (ConnectionConfig r : remote) {
            if (r == null || isBlank(r.id) || r.type == null || !TYPES.contains(r.type.toUpperCase())) {
                continue;
            }
            r.type = r.type.toUpperCase();
            String pwdEnc = r.passwordEnc == null ? "" : r.passwordEnc;
            boolean pwdUsable = true;
            String remotePlain = "";
            if (!pwdEnc.isEmpty()) {
                if (remoteCrypto != null) {
                    try {
                        remotePlain = remoteCrypto.decrypt(pwdEnc);
                        pwdEnc = crypto.encrypt(remotePlain);
                    } catch (Exception e) {
                        pwdUsable = false;
                        warnings++;
                    }
                } else {
                    pwdUsable = false;
                    warnings++;
                }
            }
            if (isBlank(r.name) || isBlank(r.host)) {
                continue;
            }
            long rTime = Math.max(r.updatedAt > 0 ? r.updatedAt : 0L, r.createdAt);
            ConnectionConfig l = get(r.id);
            if (l == null) {
                ConnectionConfig n = new ConnectionConfig();
                n.id = r.id;
                n.name = r.name.trim();
                n.type = r.type;
                n.host = r.host.trim();
                n.port = r.port > 0 ? r.port : defaultPort(r.type);
                n.username = r.username == null ? "" : r.username.trim();
                n.passwordEnc = pwdUsable ? pwdEnc : "";
                n.database = r.database == null ? "" : r.database.trim();
                n.sshTunnelId = r.sshTunnelId == null ? "" : r.sshTunnelId.trim();
                n.authType = r.authType == null || r.authType.isEmpty() ? "password" : r.authType;
                n.privateKey = r.privateKey == null ? "" : r.privateKey;
                n.sslMode = r.sslMode == null ? "" : r.sslMode;
                n.sslCa = r.sslCa == null ? "" : r.sslCa;
                n.sslCert = r.sslCert == null ? "" : r.sslCert;
                n.sslKey = r.sslKey == null ? "" : r.sslKey;
                n.proxyUrl = r.proxyUrl == null ? "" : r.proxyUrl;
                n.sentinelMaster = r.sentinelMaster == null ? "" : r.sentinelMaster;
                n.jumpChain = r.jumpChain == null ? "" : r.jumpChain;
                String rgid = r.groupId == null ? "" : r.groupId.trim();
                n.groupId = (rgid.isEmpty() || findGroup(rgid) != null) ? rgid : "";
                n.createdAt = r.createdAt > 0 ? r.createdAt : System.currentTimeMillis();
                n.updatedAt = rTime;
                connections.add(n);
                added++;
                continue;
            }
            long lTime = Math.max(l.updatedAt > 0 ? l.updatedAt : 0L, l.createdAt);
            // compare passwords by plaintext (AES-GCM re-encryption always changes the ciphertext)
            boolean pwdDiffers = false;
            if (pwdUsable) {
                String lp = l.passwordEnc == null ? "" : l.passwordEnc;
                String lPlain;
                try {
                    lPlain = crypto.decrypt(lp);
                } catch (Exception ex) {
                    lPlain = null;
                }
                if (lPlain == null) {
                    pwdDiffers = !pwdEnc.isEmpty();
                } else {
                    pwdDiffers = !Objects.equals(lPlain, remotePlain);
                }
            }
            boolean differs = differs(l, r, pwdDiffers);
            if (rTime > lTime) {
                String keepPwd = l.passwordEnc;
                l.name = r.name.trim();
                l.type = r.type;
                l.host = r.host.trim();
                l.port = r.port > 0 ? r.port : l.port;
                l.username = r.username == null ? "" : r.username.trim();
                l.database = r.database == null ? "" : r.database.trim();
                l.sshTunnelId = r.sshTunnelId == null ? "" : r.sshTunnelId.trim();
                l.authType = r.authType == null || r.authType.isEmpty() ? "password" : r.authType;
                l.privateKey = r.privateKey == null ? "" : r.privateKey;
                l.sslMode = r.sslMode == null ? "" : r.sslMode;
                l.sslCa = r.sslCa == null ? "" : r.sslCa;
                l.sslCert = r.sslCert == null ? "" : r.sslCert;
                l.sslKey = r.sslKey == null ? "" : r.sslKey;
                l.proxyUrl = r.proxyUrl == null ? "" : r.proxyUrl;
                l.sentinelMaster = r.sentinelMaster == null ? "" : r.sentinelMaster;
                l.jumpChain = r.jumpChain == null ? "" : r.jumpChain;
                if (r.groupId != null && (remoteHasGroups || !r.groupId.trim().isEmpty())) {
                    String rgid = r.groupId.trim();
                    if (rgid.isEmpty() || findGroup(rgid) != null) {
                        l.groupId = rgid;
                    }
                }
                l.passwordEnc = pwdUsable ? pwdEnc : (keepPwd == null ? "" : keepPwd);
                l.updatedAt = rTime;
                updated++;
            } else if (rTime < lTime) {
                if ((l.passwordEnc == null || l.passwordEnc.isEmpty()) && pwdUsable && !pwdEnc.isEmpty()) {
                    l.passwordEnc = pwdEnc;
                    l.updatedAt = System.currentTimeMillis();
                    updated++;
                } else if (differs) {
                    keptLocal++;
                    conflicts.add(l.name);
                } else {
                    unchanged++;
                }
            } else {
                if (differs) {
                    keptLocal++;
                    conflicts.add(l.name);
                } else {
                    unchanged++;
                }
            }
        }
        if (added + updated > 0) {
            persist();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("added", added);
        out.put("updated", updated);
        out.put("keptLocal", keptLocal);
        out.put("unchanged", unchanged);
        out.put("conflicts", conflicts);
        out.put("warnings", warnings);
        out.put("groupsAdded", groupsAdded);
        out.put("groupsUpdated", groupsUpdated);
        return out;
    }

    private static boolean differs(ConnectionConfig l, ConnectionConfig r, boolean pwdDiffers) {
        if (!Objects.equals(l.name, r.name == null ? "" : r.name.trim())) return true;
        if (!Objects.equals(l.type, r.type)) return true;
        if (!Objects.equals(l.host, r.host == null ? "" : r.host.trim())) return true;
        if (l.port != r.port) return true;
        if (!Objects.equals(l.username == null ? "" : l.username, r.username == null ? "" : r.username.trim())) return true;
        if (!Objects.equals(l.database == null ? "" : l.database, r.database == null ? "" : r.database.trim())) return true;
        if (!Objects.equals(l.sshTunnelId == null ? "" : l.sshTunnelId, r.sshTunnelId == null ? "" : r.sshTunnelId.trim())) return true;
        if (!Objects.equals(l.groupId == null ? "" : l.groupId, r.groupId == null ? "" : r.groupId.trim())) return true;
        if (!Objects.equals(l.authType == null ? "" : l.authType, r.authType == null ? "" : r.authType)) return true;
        if (!Objects.equals(l.privateKey == null ? "" : l.privateKey, r.privateKey == null ? "" : r.privateKey.trim())) return true;
        if (!Objects.equals(l.sslMode == null ? "" : l.sslMode, r.sslMode == null ? "" : r.sslMode.trim())) return true;
        if (!Objects.equals(l.proxyUrl == null ? "" : l.proxyUrl, r.proxyUrl == null ? "" : r.proxyUrl.trim())) return true;
        if (!Objects.equals(l.sentinelMaster == null ? "" : l.sentinelMaster, r.sentinelMaster == null ? "" : r.sentinelMaster.trim())) return true;
        if (!Objects.equals(l.jumpChain == null ? "" : l.jumpChain, r.jumpChain == null ? "" : r.jumpChain.trim())) return true;
        if (pwdDiffers) return true;
        return false;
    }

    public synchronized List<ConnectionView> listViews() {
        List<ConnectionView> out = new ArrayList<>();
        for (ConnectionConfig c : connections) {
            out.add(ConnectionView.from(c, tunnelName(c.sshTunnelId)));
        }
        return out;
    }
}
