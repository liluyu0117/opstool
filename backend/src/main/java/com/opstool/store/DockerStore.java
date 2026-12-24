package com.opstool.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.opstool.model.ConnectionConfig;
import com.opstool.model.DockerConnectionConfig;
import com.opstool.util.ApiException;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
public class DockerStore {

    private static final Set<String> MODES = Set.of("socket", "tcp", "ssh");

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = Paths.get(System.getProperty("user.home"), ".opstool");
    private final Path file = dir.resolve("docker.json");
    private final ConnectionStore connectionStore;
    private final List<DockerConnectionConfig> list = new ArrayList<>();

    public DockerStore(ConnectionStore connectionStore) {
        this.connectionStore = connectionStore;
    }

    @PostConstruct
    public synchronized void load() {
        try {
            if (Files.exists(file)) {
                List<DockerConnectionConfig> loaded = mapper.readValue(
                        Files.readString(file, StandardCharsets.UTF_8),
                        new TypeReference<List<DockerConnectionConfig>>() {});
                list.clear();
                list.addAll(loaded);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to read docker connections: " + e.getMessage(), e);
        }
    }

    public synchronized List<DockerConnectionConfig> list() {
        return new ArrayList<>(list);
    }

    public synchronized DockerConnectionConfig get(String id) {
        for (DockerConnectionConfig c : list) {
            if (c.id.equals(id)) {
                return c;
            }
        }
        return null;
    }

    public synchronized DockerConnectionConfig save(String id, Map<String, Object> body) {
        DockerConnectionConfig c = id == null ? new DockerConnectionConfig() : get(id);
        if (id != null && c == null) {
            throw new ApiException("Docker 连接不存在");
        }
        String mode = str(body.get("mode"), "tcp").toLowerCase();
        if (!MODES.contains(mode)) {
            throw new ApiException("不支持的连接方式: " + mode);
        }
        String name = str(body.get("name"), "").trim();
        if (name.isEmpty()) {
            name = "Docker";
        }
        String host = str(body.get("host"), "127.0.0.1").trim();
        int port = parseInt(body.get("port"), 2375);
        String socketPath = str(body.get("socketPath"), "/var/run/docker.sock").trim();
        String sshTunnelId = str(body.get("sshTunnelId"), "").trim();
        if ("ssh".equals(mode)) {
            ConnectionConfig s = connectionStore.get(sshTunnelId);
            if (s == null || !"SSH".equals(s.type)) {
                throw new ApiException("请选择一台 SSH 服务器作为 Docker 隧道");
            }
        }
        if ("tcp".equals(mode) && host.isEmpty()) {
            throw new ApiException("请填写 Docker 守护进程主机地址");
        }
        if (c.id == null) {
            c.id = UUID.randomUUID().toString();
            c.createdAt = System.currentTimeMillis();
        }
        c.name = name;
        c.mode = mode;
        c.host = host;
        c.port = port > 0 ? port : 2375;
        c.socketPath = socketPath;
        c.sshTunnelId = sshTunnelId;
        if (!list.contains(c)) {
            list.add(c);
        }
        persist();
        return c;
    }

    public synchronized void delete(String id) {
        DockerConnectionConfig c = get(id);
        if (c == null) {
            throw new ApiException("Docker 连接不存在");
        }
        list.remove(c);
        persist();
    }

    private static String str(Object o, String def) {
        return o == null ? def : String.valueOf(o);
    }

    private static int parseInt(Object o, int def) {
        try {
            return o == null ? def : Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private void persist() {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("docker.json.tmp");
            Files.writeString(tmp, mapper.writeValueAsString(list), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to save docker connections: " + e.getMessage(), e);
        }
    }
}
