package com.opstool.service;

import com.opstool.util.ApiException;
import com.opstool.util.Errs;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class ToolsService {

    public Map<String, Object> urlTiming(String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            throw new ApiException("URL 格式不正确，请以 http:// 或 https:// 开头");
        }
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(8))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(20))
                    .GET()
                    .build();
            long t0 = System.nanoTime();
            HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
            long t1 = System.nanoTime();
            long size = 0;
            try (InputStream in = resp.body()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    size += n;
                    if (size > 5_000_000L) {
                        break;
                    }
                }
            }
            long t2 = System.nanoTime();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", resp.statusCode());
            out.put("waitMs", Math.round((t1 - t0) / 1_000_000.0));
            out.put("downloadMs", Math.round((t2 - t1) / 1_000_000.0));
            out.put("totalMs", Math.round((t2 - t0) / 1_000_000.0));
            out.put("size", size);
            out.put("contentType", resp.headers().firstValue("content-type").orElse("-"));
            out.put("finalUrl", resp.uri().toString());
            return out;
        } catch (Exception e) {
            throw new ApiException("请求失败: " + Errs.message(e));
        }
    }

    public List<Map<String, Object>> portLookup(int port) {
        if (port < 1 || port > 65535) {
            throw new ApiException("端口必须在 1-65535 之间");
        }
        if (!isWindows()) {
            return portLookupUnix(port);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String netstat = run(new String[]{"cmd", "/c", "netstat -ano -p tcp"});
        String suffix = ":" + port;
        for (String line : netstat.split("\\r?\\n")) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length < 5) {
                continue;
            }
            String state = parts[3];
            if (!"LISTENING".equalsIgnoreCase(state)) {
                continue;
            }
            if (!parts[1].endsWith(suffix)) {
                continue;
            }
            String pidText = parts[4];
            if (!pidText.matches("\\d+")) {
                continue;
            }
            String key = parts[1] + "|" + pidText;
            if (!seen.add(key)) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("address", parts[1]);
            m.put("port", port);
            m.put("protocol", parts[0]);
            m.put("state", state);
            m.put("pid", Integer.parseInt(pidText));
            m.put("process", processName(pidText));
            out.add(m);
        }
        return out;
    }

    private List<Map<String, Object>> portLookupUnix(int port) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String lsof = run(new String[]{"sh", "-c", "lsof -nP -iTCP:" + port + " -sTCP:LISTEN"});
            for (String line : lsof.split("\\r?\\n")) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length >= 2 && parts[1].matches("\\d+")) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("address", "0.0.0.0:" + port);
                    m.put("port", port);
                    m.put("protocol", "TCP");
                    m.put("state", "LISTENING");
                    m.put("pid", Integer.parseInt(parts[1]));
                    m.put("process", parts[0]);
                    out.add(m);
                }
            }
        } catch (Exception e) {
            throw new ApiException("端口查询失败: " + Errs.message(e));
        }
        return out;
    }

    private String processName(String pid) {
        try {
            String csv = run(new String[]{"cmd", "/c", "tasklist /FI \"PID eq " + pid + "\" /FO CSV /NH"});
            for (String line : csv.split("\\r?\\n")) {
                String t = line.trim();
                if (t.startsWith("\"")) {
                    int end = t.indexOf('"', 1);
                    if (end > 1) {
                        return t.substring(1, end);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "-";
    }

    public Map<String, Object> killPid(int pid) {
        if (pid <= 0) {
            throw new ApiException("PID 不合法");
        }
        try {
            ProcessBuilder pb = isWindows()
                    ? new ProcessBuilder("cmd", "/c", "taskkill /PID " + pid + " /F")
                    : new ProcessBuilder("sh", "-c", "kill -9 " + pid);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String output;
            try (InputStream in = p.getInputStream()) {
                output = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
            }
            int code = p.waitFor();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", code == 0);
            out.put("message", code == 0 ? "已结束进程 " + pid : ("结束进程失败: " + output));
            return out;
        } catch (Exception e) {
            throw new ApiException("结束进程失败: " + Errs.message(e));
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static String run(String[] cmd) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String output;
            try (InputStream in = p.getInputStream()) {
                output = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            }
            p.waitFor();
            return output;
        } catch (Exception e) {
            throw new ApiException("执行命令失败: " + Errs.message(e));
        }
    }
}
