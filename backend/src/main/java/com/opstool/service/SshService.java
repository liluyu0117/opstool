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
        JSch jsch = new JSch();
        if (c.privateKey != null && !c.privateKey.trim().isEmpty() && Files.exists(Paths.get(c.privateKey.trim()))) {
            String kp = store.keyPass(c);
            if (kp != null && !kp.isEmpty()) jsch.addIdentity(c.privateKey.trim(), kp);
            else jsch.addIdentity(c.privateKey.trim());
        }
        Session session = jsch.getSession(c.username == null ? "" : c.username, hp[0], sshPort);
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
        String tunnelId = target.sshTunnelId;
        if (tunnelId == null || tunnelId.isEmpty()) {
            return new Object[]{targetHost, targetPort};
        }
        ConnectionConfig jump = store.get(tunnelId);
        if (jump == null) {
            throw new ApiException("关联的跳板机连接已不存在");
        }
        Tunnel existing = tunnels.get(target.id);
        if (existing != null && existing.session.isConnected()) {
            return new Object[]{"127.0.0.1", existing.localPort};
        }
        synchronized (this) {
            existing = tunnels.get(target.id);
            if (existing != null && existing.session.isConnected()) {
                return new Object[]{"127.0.0.1", existing.localPort};
            }
            closeQuietly(existing);
            Session session = null;
            try {
                session = openSession(jump);
                int freePort;
                try (ServerSocket ss = new ServerSocket(0)) {
                    freePort = ss.getLocalPort();
                }
                int bound = session.setPortForwardingL(freePort, targetHost, targetPort);
                Tunnel t = new Tunnel(target.id, jump.id, session, bound);
                tunnels.put(target.id, t);
                return new Object[]{"127.0.0.1", bound};
            } catch (Exception e) {
                if (session != null) {
                    session.disconnect();
                }
                throw new ApiException("SSH 隧道建立失败 (" + jump.name + " -> " + targetHost + ":" + targetPort + "): " + Errs.message(e));
            }
        }
    }

    public void closeTunnelsFor(String connId) {
        tunnels.entrySet().removeIf(entry -> {
            Tunnel t = entry.getValue();
            if (t.ownerId.equals(connId) || t.jumpId.equals(connId)) {
                closeQuietly(t);
                return true;
            }
            return false;
        });
    }

    private void closeQuietly(Tunnel t) {
        if (t != null) {
            try {
                t.session.disconnect();
            } catch (Exception ignored) {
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
        final String jumpId;
        final Session session;
        final int localPort;

        Tunnel(String ownerId, String jumpId, Session session, int localPort) {
            this.ownerId = ownerId;
            this.jumpId = jumpId;
            this.session = session;
            this.localPort = localPort;
        }
    }
}
