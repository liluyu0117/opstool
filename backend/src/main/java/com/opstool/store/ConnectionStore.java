package com.opstool.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.opstool.model.ConnectionConfig;
import com.opstool.model.ConnectionInput;
import com.opstool.model.ConnectionView;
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
    private final Path dir = Paths.get(System.getProperty("user.home"), ".opstool");
    private final Path file = dir.resolve("connections.json");
    private final CryptoUtil crypto = new CryptoUtil(dir.resolve("secret.key"));
    private final List<ConnectionConfig> connections = new ArrayList<>();

    @PostConstruct
    public synchronized void load() {
        try {
            if (Files.exists(file)) {
                List<ConnectionConfig> loaded = mapper.readValue(
                        Files.readString(file, StandardCharsets.UTF_8),
                        new TypeReference<List<ConnectionConfig>>() {});
                connections.clear();
                connections.addAll(loaded);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to read connections file: " + e.getMessage(), e);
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

        boolean passwordProvided = in.password != null && !in.password.isEmpty();
        if (creating || passwordProvided) {
            c.passwordEnc = crypto.encrypt(in.password == null ? "" : in.password);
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
        try {
            if (payload != null && payload.get("connections") instanceof List<?> list) {
                for (Object o : list) {
                    remote.add(mapper.convertValue(o, ConnectionConfig.class));
                }
                remoteKey = payload.get("key") == null ? "" : String.valueOf(payload.get("key"));
            }
        } catch (Exception e) {
            throw new ApiException("云盘连接数据格式错误: " + e.getMessage());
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
