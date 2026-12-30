package com.opstool.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opstool.model.ConnectionConfig;
import com.opstool.model.DockerConnectionConfig;
import com.opstool.util.ApiException;
import com.opstool.util.Errs;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class DockerService {

    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final SshService sshService;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http;

    public DockerService(SshService sshService) {
        this.sshService = sshService;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();
    }

    private String base(DockerConnectionConfig c) throws Exception {
        if ("socket".equals(c.mode)) {
            throw new ApiException("当前版本暂不支持本地 Unix Socket 直连，请使用 TCP 方式（例如 tcp://127.0.0.1:2375）或 SSH 隧道");
        }
        String host = c.host == null || c.host.isBlank() ? "127.0.0.1" : c.host;
        int port = c.port > 0 ? c.port : 2375;
        if ("ssh".equals(c.mode)) {
            ConnectionConfig tmp = new ConnectionConfig();
            tmp.id = "docker:" + c.id;
            tmp.type = "MYSQL"; // endpoint() only uses host/port/sshTunnelId
            tmp.host = host;
            tmp.port = port;
            tmp.sshTunnelId = c.sshTunnelId;
            Object[] ep = sshService.endpoint(tmp);
            host = String.valueOf(ep[0]);
            port = (Integer) ep[1];
        }
        return "http://" + host + ":" + port;
    }

    private String call(DockerConnectionConfig c, String method, String path) {
        try {
            URI uri = URI.create(base(c) + path);
            HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20));
            if ("POST".equals(method)) {
                b.POST(HttpRequest.BodyPublishers.noBody());
            } else {
                b.GET();
            }
            HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            int code = resp.statusCode();
            if (code >= 400) {
                String body = resp.body() == null ? "" : resp.body();
                if (body.length() > 200) {
                    body = body.substring(0, 200);
                }
                throw new ApiException("Docker API 错误 (" + code + "): " + body);
            }
            return resp.body();
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("Docker 请求失败: " + Errs.message(e));
        }
    }

    private JsonNode json(DockerConnectionConfig c, String path) {
        try {
            String body = call(c, "GET", path);
            return body == null || body.isBlank() ? mapper.nullNode() : mapper.readTree(body);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("解析 Docker 响应失败: " + Errs.message(e));
        }
    }

    public Map<String, Object> test(DockerConnectionConfig c) {
        JsonNode v = json(c, "/version");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("message", "Docker " + v.path("Version").asText("?") + " · API " + v.path("ApiVersion").asText("?"));
        return out;
    }

    public List<Map<String, Object>> containers(DockerConnectionConfig c) {
        JsonNode arr = json(c, "/containers/json?all=1");
        List<Map<String, Object>> out = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            for (JsonNode n : arr) {
                String name = n.path("Names").isArray() && n.path("Names").size() > 0
                        ? n.path("Names").get(0).asText("").replaceFirst("^/", "") : "";
                String ports = "";
                if (n.path("Ports").isArray()) {
                    List<String> ps = new ArrayList<>();
                    for (JsonNode p : n.path("Ports")) {
                        String ip = p.path("IP").asText("");
                        String priv = p.path("PrivatePort").asText("");
                        String pub = p.path("PublicPort").asText("");
                        if (!pub.isEmpty()) {
                            ps.add((ip.isEmpty() ? "" : ip + ":") + pub + "→" + priv + "/" + p.path("Type").asText("tcp"));
                        }
                    }
                    ports = String.join(", ", ps);
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", n.path("Id").asText(""));
                m.put("name", name);
                m.put("image", n.path("Image").asText(""));
                m.put("state", n.path("State").asText(""));
                m.put("status", n.path("Status").asText(""));
                m.put("ports", ports.isEmpty() ? "-" : ports);
                long created = n.path("Created").asLong(0);
                m.put("created", created > 0 ? TIME_FMT.format(Instant.ofEpochSecond(created)) : "-");
                out.add(m);
            }
        }
        return out;
    }

    public List<Map<String, Object>> images(DockerConnectionConfig c) {
        JsonNode arr = json(c, "/images/json");
        List<Map<String, Object>> out = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            for (JsonNode n : arr) {
                String repo = "<none>";
                String tag = "<none>";
                if (n.path("RepoTags").isArray() && n.path("RepoTags").size() > 0) {
                    String rt = n.path("RepoTags").get(0).asText("");
                    int idx = rt.lastIndexOf(':');
                    if (idx > 0) {
                        repo = rt.substring(0, idx);
                        tag = rt.substring(idx + 1);
                    } else {
                        repo = rt;
                        tag = "latest";
                    }
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", n.path("Id").asText("").replaceFirst("^sha256:", ""));
                m.put("repo", repo);
                m.put("tag", tag);
                m.put("size", humanSize(n.path("Size").asLong(0)));
                long created = n.path("Created").asLong(0);
                m.put("created", created > 0 ? TIME_FMT.format(Instant.ofEpochSecond(created)) : "-");
                out.add(m);
            }
        }
        return out;
    }

    public List<Map<String, Object>> volumes(DockerConnectionConfig c) {
        JsonNode arr = json(c, "/volumes").path("Volumes");
        List<Map<String, Object>> out = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            for (JsonNode n : arr) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", n.path("Name").asText(""));
                m.put("driver", n.path("Driver").asText(""));
                m.put("mount", n.path("Mountpoint").asText(""));
                m.put("created", n.path("CreatedAt").asText("-"));
                out.add(m);
            }
        }
        return out;
    }

    public List<Map<String, Object>> networks(DockerConnectionConfig c) {
        JsonNode arr = json(c, "/networks");
        List<Map<String, Object>> out = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            for (JsonNode n : arr) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", n.path("Name").asText(""));
                m.put("driver", n.path("Driver").asText(""));
                JsonNode cfg = n.path("IPAM").path("Config");
                m.put("subnet", cfg.isArray() && cfg.size() > 0 ? cfg.get(0).path("Subnet").asText("-") : "-");
                m.put("gateway", cfg.isArray() && cfg.size() > 0 ? cfg.get(0).path("Gateway").asText("-") : "-");
                m.put("containers", n.path("Containers").size());
                out.add(m);
            }
        }
        return out;
    }

    public Map<String, Object> containerLogs(DockerConnectionConfig c, String containerId, int tail) {
        validateId(containerId);
        int n = Math.max(1, Math.min(2000, tail <= 0 ? 300 : tail));
        try {
            URI uri = URI.create(base(c) + "/containers/" + containerId + "/logs?stdout=1&stderr=1&timestamps=0&tail=" + n);
            HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).GET().build();
            HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            int code = resp.statusCode();
            if (code >= 400) {
                String body = resp.body() == null ? "" : new String(resp.body(), StandardCharsets.UTF_8);
                if (body.length() > 200) {
                    body = body.substring(0, 200);
                }
                throw new ApiException("Docker API 错误 (" + code + "): " + body);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("containerId", containerId);
            out.put("logs", demuxDockerLogs(resp.body()));
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("读取容器日志失败: " + Errs.message(e));
        }
    }

    /** Docker logs endpoint returns an 8-byte multiplexed frame header per chunk; strip it when present. */
    private static String demuxDockerLogs(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int i = 0;
        boolean framed = true;
        while (i + 8 <= data.length) {
            int stream = data[i] & 0xff;
            int size = ((data[i + 4] & 0xff) << 24) | ((data[i + 5] & 0xff) << 16)
                    | ((data[i + 6] & 0xff) << 8) | (data[i + 7] & 0xff);
            if (stream > 2 || size < 0 || i + 8 + size > data.length) {
                framed = false;
                break;
            }
            out.write(data, i + 8, size);
            i += 8 + size;
        }
        if (!framed || i != data.length) {
            return new String(data, StandardCharsets.UTF_8);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    public void containerAction(DockerConnectionConfig c, String containerId, String action) {
        if (!"start".equals(action) && !"stop".equals(action) && !"restart".equals(action)) {
            throw new ApiException("不支持的操作: " + action);
        }
        validateId(containerId);
        call(c, "POST", "/containers/" + containerId + "/" + action);
    }

    private static void validateId(String id) {
        if (id == null || !id.matches("[a-zA-Z0-9_.-]{1,80}")) {
            throw new ApiException("容器 ID 不合法");
        }
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        String[] units = {"KB", "MB", "GB", "TB"};
        double v = bytes / 1024.0;
        int i = 0;
        while (v >= 1024 && i < units.length - 1) {
            v /= 1024;
            i++;
        }
        return (v >= 100 ? String.format("%.0f", v) : String.format("%.1f", v)) + " " + units[i];
    }
}
