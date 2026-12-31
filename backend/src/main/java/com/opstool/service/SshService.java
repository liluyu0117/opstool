package com.opstool.service;

import com.jcraft.jsch.JSch;
import com.jcraft.jsch.ProxyHTTP;
import com.jcraft.jsch.ProxySOCKS5;
import com.jcraft.jsch.Session;
import java.nio.file.Files;
import java.nio.file.Paths;
import com.opstool.model.ConnectionConfig;
import com.opstool.store.ConnectionStore;
import com.opstool.util.ApiException;
import com.opstool.util.Errs;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.net.ServerSocket;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Opens SSH sessions and maintains cached local port-forwarding tunnels
 * (jump host -> target database/redis server).
 */
@Service
public class SshService {

    private final ConnectionStore store;
    private final Map<String, Tunnel> tunnels = new ConcurrentHashMap<>();

    public SshService(ConnectionStore store) {
        this.store = store;
    }

    /**
     * Normalizes a host field that may include the port (e.g. "host:6379", "host1:6379,host2:6379"
     * or "[::1]:6379"). Returns {host, port}.
     */
    public static String[] splitHostPort(String rawHost, int fallbackPort) {
        String host = rawHost == null ? "" : rawHost.trim();
        int port = fallbackPort;
        // Multiple seeds are handled by callers; for a tunnel target use the first seed.
        int sep = host.indexOf(',');
        if (sep > 0) {
            host = host.substring(0, sep).trim();
        }
        if (host.startsWith("[")) {
            int rb = host.indexOf(']');
            if (rb > 0) {
                String rest = host.substring(rb + 1).trim();
                String h = host.substring(1, rb).trim();
                if (rest.startsWith(":")) {
                    try {
                        port = Integer.parseInt(rest.substring(1).trim());
                    } catch (Exception ignore) {
                        // keep fallback port
                    }
                }
                host = h;
            }
        } else {
            int i = host.lastIndexOf(':');
            if (i > 0 && host.indexOf(':') == i) {
                String tail = host.substring(i + 1).trim();
                if (tail.matches("\\d+")) {
                    try {
                        port = Integer.parseInt(tail);
                        host = host.substring(0, i).trim();
                    } catch (Exception ignore) {
                        // keep original host/port
                    }
                }
            }
        }
        return new String[]{host, String.valueOf(port)};
    }

    public Session openSession(ConnectionConfig c) throws Exception {
        if (!"SSH".equals(c.type)) {
            throw new ApiException("不是 SSH 连接");
        }
        String[] hp = splitHostPort(c.host, c.port);
        int sshPort;
        try {
            sshPort = Integer.parseInt(hp[1]);
        } catch (Exception e) {
            sshPort = c.port;
        }
        return openSessionAt(c, hp[0], sshPort);
    }

    private Session openSessionAt(ConnectionConfig c, String host, int sshPort) throws Exception {
        JSch jsch = new JSch();
        if (c.privateKey != null && !c.privateKey.trim().isEmpty() && Files.exists(Paths.get(c.privateKey.trim()))) {
            String kp = store.keyPass(c);
            if (kp != null && !kp.isEmpty()) jsch.addIdentity(c.privateKey.trim(), kp);
            else jsch.addIdentity(c.privateKey.trim());
        }
        Session session = jsch.getSession(c.username == null ? "" : c.username, host, sshPort);
        String pwd = store.password(c);
        if (pwd != null && !pwd.isEmpty()) {
            session.setPassword(pwd);
        }
        String proxy = c.proxyUrl == null ? "" : c.proxyUrl.trim();
        if (!proxy.isEmpty()) {
            java.net.URI pu = java.net.URI.create(proxy);
            String ph = pu.getHost();
            int pp = pu.getPort() > 0 ? pu.getPort() : ("socks5".equalsIgnoreCase(pu.getScheme()) ? 1080 : 80);
            if ("socks5".equalsIgnoreCase(pu.getScheme())) session.setProxy(new ProxySOCKS5(ph, pp));
            else session.setProxy(new ProxyHTTP(ph, pp));
        }
        session.setConfig("StrictHostKeyChecking", "no");
        if ("key".equalsIgnoreCase(c.authType) || (c.privateKey != null && !c.privateKey.trim().isEmpty())) {
            session.setConfig("PreferredAuthentications", "publickey,password,keyboard-interactive");
        } else {
            session.setConfig("PreferredAuthentications", "password,keyboard-interactive,publickey");
        }
        session.connect(8000);
        return session;
    }

    /**
     * Resolves the effective host/port for a target connection, creating an SSH tunnel if needed.
     *
     * @return {host, port}
     */
    public Object[] endpoint(ConnectionConfig target) throws Exception {
        String[] hp = splitHostPort(target.host, target.port);
        String targetHost = hp[0];
        int targetPort;
        try {
            targetPort = Integer.parseInt(hp[1]);
        } catch (Exception e) {
            targetPort = target.port;
        }
        java.util.List<ConnectionConfig> jumps = new java.util.ArrayList<>();
        if (target.sshTunnelId != null && !target.sshTunnelId.trim().isEmpty()) {
            for (String id : target.sshTunnelId.split("[,;\\s]+")) {
                if (id.trim().isEmpty()) continue;
                ConnectionConfig j = store.get(id.trim());
                if (j == null) throw new ApiException("关联的跳板机连接已不存在: " + id);
                jumps.add(j);
            }
        }
        if (target.jumpChain != null && !target.jumpChain.trim().isEmpty()) {
            for (String id : target.jumpChain.split("[,;\\s]+")) {
                if (id.trim().isEmpty()) continue;
                ConnectionConfig j = store.get(id.trim());
                if (j == null) throw new ApiException("关联的二级跳板机连接已不存在: " + id);
                jumps.add(j);
            }
        }
        if (jumps.isEmpty()) {
            return new Object[]{targetHost, targetPort};
        }
        Tunnel existing = tunnels.get(target.id);
        if (existing != null && existing.isConnected()) {
            return new Object[]{"127.0.0.1", existing.localPort};
        }
        synchronized (this) {
            existing = tunnels.get(target.id);
            if (existing != null && existing.isConnected()) {
                return new Object[]{"127.0.0.1", existing.localPort};
            }
            closeQuietly(existing);
            java.util.List<Session> opened = new java.util.ArrayList<>();
            try {
                int prevPort = 0;
                int finalPort = 0;
                for (int i = 0; i < jumps.size(); i++) {
                    ConnectionConfig jump = jumps.get(i);
                    Session session;
                    if (i == 0) {
                        session = openSession(jump);
                    } else {
                        session = openSessionAt(jump, "127.0.0.1", prevPort);
                    }
                    opened.add(session);
                    String nextHost;
                    int nextPort;
                    if (i < jumps.size() - 1) {
                        String[] nhp = splitHostPort(jumps.get(i + 1).host, jumps.get(i + 1).port);
                        nextHost = nhp[0];
                        try { nextPort = Integer.parseInt(nhp[1]); } catch (Exception e) { nextPort = jumps.get(i + 1).port; }
                    } else {
                        nextHost = targetHost;
                        nextPort = targetPort;
                    }
                    int freePort;
                    try (ServerSocket ss = new ServerSocket(0)) {
                        freePort = ss.getLocalPort();
                    }
                    int bound = session.setPortForwardingL("127.0.0.1", freePort, nextHost, nextPort);
                    prevPort = bound;
                    finalPort = bound;
                    if (i < jumps.size() - 1) {
                        // give the forward a moment before opening the next hop through it
                        Thread.sleep(120);
                    }
                }
                java.util.List<String> jids = new java.util.ArrayList<>();
                for (ConnectionConfig j : jumps) jids.add(j.id);
                Tunnel t = new Tunnel(target.id, jids, opened, finalPort);
                tunnels.put(target.id, t);
                return new Object[]{"127.0.0.1", finalPort};
            } catch (Exception e) {
                for (Session ss : opened) {
                    try { ss.disconnect(); } catch (Exception ignore) { /* ignore */ }
                }
                throw new ApiException("SSH 隧道建立失败 (" + jumps.get(0).name + " -> " + targetHost + ":" + targetPort + "): " + Errs.message(e));
            }
        }
    }

    public void closeTunnelsFor(String connId) {
        tunnels.entrySet().removeIf(entry -> {
            Tunnel t = entry.getValue();
            if (t.ownerId.equals(connId) || t.jumpIds.contains(connId)) {
                closeQuietly(t);
                return true;
            }
            return false;
        });
    }

    private void closeQuietly(Tunnel t) {
        if (t != null) {
            for (Session s : t.sessions) {
                try {
                    s.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        tunnels.values().forEach(this::closeQuietly);
        tunnels.clear();
    }

    private static final class Tunnel {
        final String ownerId;
        final java.util.List<String> jumpIds;
        final java.util.List<Session> sessions;
        final int localPort;

        Tunnel(String ownerId, java.util.List<String> jumpIds, java.util.List<Session> sessions, int localPort) {
            this.ownerId = ownerId;
            this.jumpIds = jumpIds;
            this.sessions = sessions;
            this.localPort = localPort;
        }

        boolean isConnected() {
            if (sessions.isEmpty()) return false;
            for (Session s : sessions) {
                if (s == null || !s.isConnected()) return false;
            }
            return true;
        }
    }
}
