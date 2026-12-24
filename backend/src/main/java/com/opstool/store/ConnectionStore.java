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
import java.util.List;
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

    public synchronized List<ConnectionView> listViews() {
        List<ConnectionView> out = new ArrayList<>();
        for (ConnectionConfig c : connections) {
            out.add(ConnectionView.from(c, tunnelName(c.sshTunnelId)));
        }
        return out;
    }
}
