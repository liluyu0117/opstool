package com.opstool.service;

import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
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

    public Session openSession(ConnectionConfig c) throws Exception {
        if (!"SSH".equals(c.type)) {
            throw new ApiException("不是 SSH 连接");
        }
        JSch jsch = new JSch();
        Session session = jsch.getSession(c.username == null ? "" : c.username, c.host, c.port);
        String pwd = store.password(c);
        if (pwd != null && !pwd.isEmpty()) {
            session.setPassword(pwd);
        }
        session.setConfig("StrictHostKeyChecking", "no");
        session.setConfig("PreferredAuthentications", "password,keyboard-interactive,publickey");
        session.connect(8000);
        return session;
    }

    /**
     * Resolves the effective host/port for a target connection, creating an SSH tunnel if needed.
     *
     * @return {host, port}
     */
    public Object[] endpoint(ConnectionConfig target) throws Exception {
        String tunnelId = target.sshTunnelId;
        if (tunnelId == null || tunnelId.isEmpty()) {
            return new Object[]{target.host, target.port};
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
                int bound = session.setPortForwardingL(freePort, target.host, target.port);
                Tunnel t = new Tunnel(target.id, jump.id, session, bound);
                tunnels.put(target.id, t);
                return new Object[]{"127.0.0.1", bound};
            } catch (Exception e) {
                if (session != null) {
                    session.disconnect();
                }
                throw new ApiException("SSH 隧道建立失败 (" + jump.name + " -> " + target.host + ":" + target.port + "): " + Errs.message(e));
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
