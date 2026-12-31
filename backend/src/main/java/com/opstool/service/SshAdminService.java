package com.opstool.service;

import com.jcraft.jsch.ChannelDirectTCPIP;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.Session;
import com.opstool.model.ConnectionConfig;
import com.opstool.store.ConnectionStore;
import com.opstool.util.ApiException;
import com.opstool.util.Errs;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SSH operational helpers: remote command execution, server monitor, process/port/system inspection and batch exec.
 */
@Service
public class SshAdminService {

    private final ConnectionStore store;
    private final SshService sshService;

    public SshAdminService(ConnectionStore store, SshService sshService) {
        this.store = store;
        this.sshService = sshService;
    }

    private ConnectionConfig sshConn(String connId) {
        ConnectionConfig c = store.get(connId);
        if (c == null) throw new ApiException("连接不存在");
        if (!"SSH".equals(c.type)) throw new ApiException("需要 SSH 连接");
        return c;
    }

    public static class ExecResult {
        public final String stdout;
        public final String stderr;
        public final int exitCode;

        ExecResult(String stdout, String stderr, int exitCode) {
            this.stdout = stdout;
            this.stderr = stderr;
            this.exitCode = exitCode;
        }
    }

    public ExecResult execResult(String connId, String command, int timeoutMs) {
        ConnectionConfig c = sshConn(connId);
        Session session = null;
        ChannelExec ch = null;
        try {
            session = sshService.openSession(c);
            ch = (ChannelExec) session.openChannel("exec");
            ch.setCommand(command);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            InputStream in = ch.getInputStream();
            ch.setErrStream(err);
            ch.connect(6000);
            long deadline = System.currentTimeMillis() + Math.max(1000, timeoutMs);
            byte[] buf = new byte[4096];
            while (true) {
                while (in.available() > 0) {
                    int n = in.read(buf);
                    if (n < 0) break;
                    out.write(buf, 0, n);
                }
                if (ch.isClosed()) break;
                if (System.currentTimeMillis() > deadline) {
                    throw new ApiException("远程命令执行超时");
                }
                Thread.sleep(30);
            }
            while (in.available() > 0) {
                int n = in.read(buf);
                if (n < 0) break;
                out.write(buf, 0, n);
            }
            int exit = ch.getExitStatus();
            return new ExecResult(out.toString(StandardCharsets.UTF_8.name()), err.toString(StandardCharsets.UTF_8.name()), exit);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("SSH 执行失败: " + Errs.message(e));
        } finally {
            if (ch != null) ch.disconnect();
            if (session != null) session.disconnect();
        }
    }

    public byte[] execBytes(String connId, String command, int timeoutMs) {
        ConnectionConfig c = sshConn(connId);
        Session session = null;
        ChannelExec ch = null;
        try {
            session = sshService.openSession(c);
            ch = (ChannelExec) session.openChannel("exec");
            ch.setCommand(command);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            InputStream in = ch.getInputStream();
            ch.connect(6000);
            long deadline = System.currentTimeMillis() + Math.max(1000, timeoutMs);
            byte[] buf = new byte[8192];
            while (true) {
                while (in.available() > 0) {
                    int n = in.read(buf);
                    if (n < 0) break;
                    out.write(buf, 0, n);
                }
                if (ch.isClosed()) break;
                if (System.currentTimeMillis() > deadline) throw new ApiException("远程命令执行超时");
                Thread.sleep(30);
            }
            while (in.available() > 0) {
                int n = in.read(buf);
                if (n < 0) break;
                out.write(buf, 0, n);
            }
            int code = ch.getExitStatus();
            if (code != 0 && out.size() == 0) {
                throw new ApiException("远程命令失败，退出码 " + code);
            }
            return out.toByteArray();
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("SSH 执行失败: " + Errs.message(e));
        } finally {
            if (ch != null) ch.disconnect();
            if (session != null) session.disconnect();
        }
    }

    public Map<String, Object> systemInfo(String connId) {
        String cmd = "echo \"OS=$(uname -s 2>/dev/null) $(uname -r 2>/dev/null)\"; " +
                "echo \"HOST=$(hostname 2>/dev/null)\"; " +
                "echo \"UPTIME=$(uptime -p 2>/dev/null || uptime 2>/dev/null)\"; " +
                "echo \"LOAD=$(cat /proc/loadavg 2>/dev/null)\"; " +
                "echo \"CPU=$(grep -m1 'model name' /proc/cpuinfo 2>/dev/null | cut -d: -f2- | xargs)\"; " +
                "echo \"CPUS=$(nproc 2>/dev/null || grep -c ^processor /proc/cpuinfo 2>/dev/null)\"; " +
                "echo \"MEM=$(awk '/MemTotal/{t=$2}/MemAvailable/{a=$2}END{printf \\\"%d|%d\\\", t, a}' /proc/meminfo 2>/dev/null)\"; " +
                "echo \"DISK=$(df -Pk / 2>/dev/null | tail -1)\"; " +
                "echo \"IPS=$(hostname -I 2>/dev/null || ip -4 addr show 2>/dev/null | awk '/inet /{print $2}' | tr '\\n' ' ')\"; " +
                "echo \"DOCKER=$(command -v docker >/dev/null 2>&1 && (docker info --format '{{.ServerVersion}}' 2>/dev/null || echo installed) || echo none)\"";
        ExecResult r = execResult(connId, cmd, 15000);
        Map<String, Object> raw = new LinkedHashMap<>();
        for (String line : r.stdout.split("\\r?\\n")) {
            int i = line.indexOf('=');
            if (i > 0) raw.put(line.substring(0, i).trim(), line.substring(i + 1).trim());
        }
        long memTotal = 0, memAvail = 0;
        String memRaw = String.valueOf(raw.getOrDefault("MEM", ""));
        if (memRaw.contains("|")) {
            String[] p = memRaw.split("\\|", 2);
            try { memTotal = Long.parseLong(p[0].trim()); } catch (Exception ignore) {}
            try { memAvail = Long.parseLong(p[1].trim()); } catch (Exception ignore) {}
        }
        String diskRaw = String.valueOf(raw.getOrDefault("DISK", ""));
        String[] dp = diskRaw.trim().split("\\s+");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("os", raw.getOrDefault("OS", ""));
        out.put("hostname", raw.getOrDefault("HOST", ""));
        out.put("uptime", raw.getOrDefault("UPTIME", ""));
        out.put("load", raw.getOrDefault("LOAD", ""));
        out.put("cpuModel", raw.getOrDefault("CPU", ""));
        out.put("cpuCount", raw.getOrDefault("CPUS", ""));
        out.put("memoryTotalKb", memTotal);
        out.put("memoryAvailableKb", memAvail);
        out.put("memoryUsedKb", Math.max(0, memTotal - memAvail));
        if (dp.length >= 4) {
            out.put("diskDevice", dp[0]);
            out.put("diskSizeKb", parseLong(dp[1]));
            out.put("diskUsedKb", parseLong(dp[2]));
            out.put("diskAvailKb", parseLong(dp[3]));
        }
        out.put("ips", raw.getOrDefault("IPS", ""));
        out.put("docker", raw.getOrDefault("DOCKER", "none"));
        return out;
    }

    public Map<String, Object> monitor(String connId) {
        String cmd = "A=$(head -1 /proc/stat 2>/dev/null); sleep 0.25; B=$(head -1 /proc/stat 2>/dev/null); echo \"A:$A\"; echo \"B:$B\"; " +
                "cat /proc/meminfo 2>/dev/null | head -6; echo '---'; cat /proc/loadavg 2>/dev/null; echo '---'; " +
                "df -Pk / 2>/dev/null | tail -1; echo '---'; cat /proc/net/dev 2>/dev/null; echo '---'; cat /proc/uptime 2>/dev/null";
        ExecResult r = execResult(connId, cmd, 12000);
        String[] parts = r.stdout.split("---", 5);
        double cpu = 0;
        String[] cpuA = null, cpuB = null;
        if (parts.length > 0) {
            for (String line : parts[0].split("\\r?\\n")) {
                if (line.startsWith("A:") && line.length() > 2) cpuA = line.substring(2).trim().split("\\s+");
                if (line.startsWith("B:") && line.length() > 2) cpuB = line.substring(2).trim().split("\\s+");
            }
        }
        if (cpuA != null && cpuB != null && cpuA.length > 4 && cpuB.length > 4) {
            long idleA = 0, totalA = 0, idleB = 0, totalB = 0;
            for (int i = 1; i < cpuA.length && i <= 8; i++) {
                long v = parseLong(cpuA[i]);
                totalA += v;
                if (i == 4) idleA = v;
            }
            for (int i = 1; i < cpuB.length && i <= 8; i++) {
                long v = parseLong(cpuB[i]);
                totalB += v;
                if (i == 4) idleB = v;
            }
            long dt = totalB - totalA;
            long di = idleB - idleA;
            if (dt > 0) cpu = Math.max(0, Math.min(100, (dt - di) * 100.0 / dt));
        }
        long memTotal = 0, memAvailable = 0;
        String[] memLines = parts.length > 0 ? parts[0].split("\\r?\\n") : new String[0];
        for (String line : memLines) {
            if (line.startsWith("MemTotal:")) memTotal = parseKb(line);
            if (line.startsWith("MemAvailable:")) memAvailable = parseKb(line);
        }
        String load = parts.length > 1 ? parts[1].trim() : "";
        long diskTotal = 0, diskUsed = 0;
        if (parts.length > 2) {
            String[] p = parts[2].trim().split("\\s+");
            if (p.length >= 4) { diskTotal = parseLong(p[1]); diskUsed = parseLong(p[2]); }
        }
        long rx = 0, tx = 0;
        if (parts.length > 3) {
            for (String line : parts[3].split("\\r?\\n")) {
                int i = line.indexOf(':');
                if (i <= 0) continue;
                String[] p = line.substring(i + 1).trim().split("\\s+");
                if (p.length >= 9) {
                    rx += parseLong(p[0]);
                    tx += parseLong(p[8]);
                }
            }
        }
        double uptime = 0;
        if (parts.length > 4) {
            String[] p = parts[4].trim().split("\\s+");
            if (p.length > 0) try { uptime = Double.parseDouble(p[0]); } catch (Exception ignore) {}
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cpuPercent", Math.round(cpu * 10) / 10.0);
        out.put("memoryTotalKb", memTotal);
        out.put("memoryAvailableKb", memAvailable);
        out.put("memoryUsedKb", Math.max(0, memTotal - memAvailable));
        out.put("memoryPercent", memTotal > 0 ? Math.round((memTotal - memAvailable) * 1000.0 / memTotal) / 10.0 : 0);
        out.put("load", load);
        out.put("diskTotalKb", diskTotal);
        out.put("diskUsedKb", diskUsed);
        out.put("diskPercent", diskTotal > 0 ? Math.round(diskUsed * 1000.0 / diskTotal) / 10.0 : 0);
        out.put("netRxBytes", rx);
        out.put("netTxBytes", tx);
        out.put("uptimeSeconds", uptime);
        return out;
    }

    public List<Map<String, Object>> processes(String connId, String query) {
        String cmd = "ps -eo pid,ppid,user,%cpu,%mem,stat,args --sort=-%cpu 2>/dev/null | head -n 201";
        ExecResult r = execResult(connId, cmd, 12000);
        List<Map<String, Object>> out = new ArrayList<>();
        String kw = query == null ? "" : query.trim().toLowerCase();
        String[] lines = r.stdout.split("\\r?\\n");
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            // pid ppid user %cpu %mem stat args...
            String[] p = line.split("\\s+", 7);
            if (p.length < 7) continue;
            String args = p[6];
            if (!kw.isEmpty() && !(line.toLowerCase().contains(kw))) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("pid", p[0]);
            row.put("ppid", p[1]);
            row.put("user", p[2]);
            row.put("cpu", p[3]);
            row.put("mem", p[4]);
            row.put("stat", p[5]);
            row.put("command", args);
            out.add(row);
        }
        return out;
    }

    public Map<String, Object> killProcess(String connId, String pid, String signal) {
        if (pid == null || !pid.matches("\\d+")) throw new ApiException("PID 无效");
        String sig = "KILL".equalsIgnoreCase(signal) ? "KILL" : "TERM";
        ExecResult r = execResult(connId, "kill -" + sig + " " + pid + " 2>&1; echo EXIT=$?", 8000);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", r.stdout.contains("EXIT=0"));
        out.put("message", r.stdout.trim());
        return out;
    }

    public Map<String, Object> ports(String connId) {
        String cmd = "(command -v ss >/dev/null 2>&1 && ss -tulnp 2>/dev/null) || (command -v netstat >/dev/null 2>&1 && netstat -tulnp 2>/dev/null) || echo 'no ss/netstat available'";
        ExecResult r = execResult(connId, cmd, 12000);
        List<Map<String, Object>> out = new ArrayList<>();
        for (String line : r.stdout.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("Netid") || t.startsWith("Proto") || t.startsWith("Active") || t.startsWith("no ss")) continue;
            String[] p = t.split("\\s+");
            Map<String, Object> row = new LinkedHashMap<>();
            if (t.contains("LISTEN") || t.startsWith("tcp") || t.startsWith("udp")) {
                row.put("raw", t);
                row.put("protocol", p.length > 0 ? p[0] : "");
                row.put("state", p.length > 1 ? p[1] : "");
                row.put("local", p.length > 4 ? p[4] : (p.length > 3 ? p[3] : ""));
                row.put("peer", p.length > 5 ? p[5] : "");
                row.put("process", p.length > 6 ? p[6] : "");
                out.add(row);
            }
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("items", out);
        res.put("raw", r.stdout);
        return res;
    }

    public Map<String, Object> batchExec(List<String> connIds, String command, int timeoutSec) {
        if (command == null || command.isBlank()) throw new ApiException("请输入要执行的命令");
        List<Map<String, Object>> results = new ArrayList<>();
        int okCount = 0;
        for (String id : connIds == null ? List.<String>of() : connIds) {
            ConnectionConfig c = store.get(id);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("connId", id);
            row.put("name", c == null ? "" : c.name);
            row.put("host", c == null ? "" : c.host);
            long t0 = System.currentTimeMillis();
            try {
                ExecResult r = execResult(id, command, Math.max(1000, timeoutSec * 1000));
                row.put("ok", r.exitCode == 0);
                row.put("stdout", r.stdout);
                row.put("stderr", r.stderr);
                row.put("exitCode", r.exitCode);
                if (r.exitCode == 0) okCount++;
            } catch (Exception e) {
                row.put("ok", false);
                row.put("stdout", "");
                row.put("stderr", e.getMessage());
                row.put("exitCode", -1);
            }
            row.put("elapsedMs", System.currentTimeMillis() - t0);
            results.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", okCount == results.size());
        out.put("total", results.size());
        out.put("success", okCount);
        out.put("results", results);
        return out;
    }

    private static long parseKb(String line) {
        String[] p = line.split("\\s+");
        return p.length >= 2 ? parseLong(p[1]) : 0;
    }

    private static long parseLong(String s) {
        try { return Long.parseLong(s == null ? "" : s.trim()); } catch (Exception e) { return 0L; }
    }

    // ==================== ad-hoc SSH tunnels ====================
    private static final class ActiveTunnel {
        String id;
        String connId;
        String connName;
        String type;
        int localPort;
        int remotePort;
        String remoteHost;
        String bindHost;
        Session session;
        ServerSocket serverSocket;
        volatile boolean running;
    }

    private final Map<String, ActiveTunnel> activeTunnels = new ConcurrentHashMap<>();

    public synchronized List<Map<String, Object>> listTunnels() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ActiveTunnel t : activeTunnels.values()) {
            out.add(tunnelView(t));
        }
        return out;
    }

    private static Map<String, Object> tunnelView(ActiveTunnel t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.id);
        m.put("connId", t.connId);
        m.put("connName", t.connName);
        m.put("type", t.type);
        m.put("localPort", t.localPort);
        m.put("remoteHost", t.remoteHost);
        m.put("remotePort", t.remotePort);
        m.put("bindHost", t.bindHost);
        m.put("running", t.running && t.session != null && t.session.isConnected());
        return m;
    }

    public synchronized Map<String, Object> createTunnel(Map<String, Object> body) {
        String connId = str(body.get("connId"));
        String type = str(body.get("type"));
        if (!List.of("local", "remote", "dynamic").contains(type)) type = "local";
        ConnectionConfig c = sshConn(connId);
        int localPort = parseInt(body.get("localPort"));
        String remoteHost = str(body.get("remoteHost")).trim();
        int remotePort = parseInt(body.get("remotePort"));
        Session session = null;
        try {
            session = sshService.openSession(c);
            ActiveTunnel t = new ActiveTunnel();
            t.id = UUID.randomUUID().toString().substring(0, 8);
            t.connId = connId;
            t.connName = c.name;
            t.type = type;
            t.remoteHost = remoteHost.isEmpty() ? "127.0.0.1" : remoteHost;
            t.remotePort = remotePort;
            if ("local".equals(type)) {
                if (remoteHost.isEmpty() || remotePort <= 0) throw new ApiException("本地转发需要填写远程主机和远程端口");
                int want = localPort <= 0 ? 0 : localPort;
                if (want == 0) {
                    try (ServerSocket ss = new ServerSocket(0)) { want = ss.getLocalPort(); }
                }
                int bound = session.setPortForwardingL("127.0.0.1", want, t.remoteHost, remotePort);
                t.localPort = bound;
                t.bindHost = "127.0.0.1";
                t.session = session;
                t.running = true;
                activeTunnels.put(t.id, t);
            } else if ("remote".equals(type)) {
                if (localPort <= 0) throw new ApiException("远程转发需要填写远程监听端口");
                int targetPort = remotePort > 0 ? remotePort : 22;
                String targetHost = remoteHost.isEmpty() ? "127.0.0.1" : remoteHost;
                session.setPortForwardingR(localPort, targetHost, targetPort);
                t.remotePort = localPort;
                t.localPort = targetPort;
                t.remoteHost = targetHost;
                t.bindHost = "0.0.0.0";
                t.session = session;
                t.running = true;
                activeTunnels.put(t.id, t);
            } else {
                int want = localPort <= 0 ? 1080 : localPort;
                ServerSocket ss = new ServerSocket(want, 50, InetAddress.getByName("127.0.0.1"));
                t.serverSocket = ss;
                t.localPort = ss.getLocalPort();
                t.bindHost = "127.0.0.1";
                t.session = session;
                t.running = true;
                final Session sForThread = session;
                final ActiveTunnel ft = t;
                Thread th = new Thread(() -> socksAcceptLoop(ss, sForThread, ft), "opstool-socks-" + t.id);
                th.setDaemon(true);
                th.start();
                activeTunnels.put(t.id, t);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("tunnel", tunnelView(t));
            return out;
        } catch (ApiException e) {
            if (session != null) try { session.disconnect(); } catch (Exception ignore) {}
            throw e;
        } catch (Exception e) {
            if (session != null) try { session.disconnect(); } catch (Exception ignore) {}
            throw new ApiException("创建 SSH 隧道失败: " + Errs.message(e));
        }
    }

    public synchronized void stopTunnel(String id) {
        ActiveTunnel t = activeTunnels.remove(id);
        if (t == null) return;
        t.running = false;
        try { if (t.serverSocket != null) t.serverSocket.close(); } catch (Exception ignore) {}
        try { if (t.session != null) t.session.disconnect(); } catch (Exception ignore) {}
    }

    private void socksAcceptLoop(ServerSocket ss, Session session, ActiveTunnel t) {
        while (t.running && !ss.isClosed()) {
            try {
                Socket client = ss.accept();
                Thread h = new Thread(() -> handleSocksClient(client, session), "opstool-socks-client-" + t.id);
                h.setDaemon(true);
                h.start();
            } catch (Exception e) {
                if (t.running) continue;
                break;
            }
        }
    }

    private void handleSocksClient(Socket client, Session session) {
        ChannelDirectTCPIP ch = null;
        try {
            client.setSoTimeout(15000);
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            int ver = in.read();
            int nMethods = in.read();
            if (ver != 5 || nMethods < 0) { client.close(); return; }
            byte[] methods = new byte[nMethods];
            for (int i = 0; i < nMethods; i++) methods[i] = (byte) in.read();
            out.write(new byte[]{5, 0});
            out.flush();
            int rver = in.read();
            int cmd = in.read();
            in.read(); // rsv
            int atyp = in.read();
            if (rver != 5 || cmd != 1) { client.close(); return; }
            String host;
            if (atyp == 1) {
                byte[] a = new byte[4];
                readFully(in, a);
                host = InetAddress.getByAddress(a).getHostAddress();
            } else if (atyp == 3) {
                int len = in.read();
                byte[] a = new byte[len];
                readFully(in, a);
                host = new String(a, java.nio.charset.StandardCharsets.UTF_8);
            } else if (atyp == 4) {
                byte[] a = new byte[16];
                readFully(in, a);
                host = InetAddress.getByAddress(a).getHostAddress();
            } else { client.close(); return; }
            int port = ((in.read() & 0xff) << 8) | (in.read() & 0xff);
            ch = (ChannelDirectTCPIP) session.openChannel("direct-tcpip");
            ch.setHost(host);
            ch.setPort(port);
            ch.setInputStream(client.getInputStream());
            ch.setOutputStream(out);
            ch.connect(8000);
            client.setSoTimeout(0);
            out.write(new byte[]{5, 0, 0, 1, 127, 0, 0, 1, 0, 0});
            out.flush();
            // wait until channel closes
            while (ch.isConnected() && !ch.isClosed()) Thread.sleep(120);
        } catch (Exception e) {
            // connection failed: close client quietly
        } finally {
            try { if (ch != null) ch.disconnect(); } catch (Exception ignore) {}
            try { client.close(); } catch (Exception ignore) {}
        }
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new IOException("eof");
            off += n;
        }
    }

    private static int parseInt(Object o) {
        try { return Integer.parseInt(str(o).trim()); } catch (Exception e) { return 0; }
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

}
