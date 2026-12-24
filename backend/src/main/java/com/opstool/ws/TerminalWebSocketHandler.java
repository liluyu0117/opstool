package com.opstool.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.Session;
import com.opstool.model.ConnectionConfig;
import com.opstool.service.SshService;
import com.opstool.store.ConnectionStore;
import com.opstool.util.Errs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Bridges a browser xterm.js instance and a remote SSH shell channel.
 * Client -> server messages: {"type":"input","data":"..."} | {"type":"resize","cols":N,"rows":N}
 * Server -> client messages: {"type":"output","data":"..."} | {"type":"connected"} | {"type":"error","message":"..."} | {"type":"exit"}
 */
@Component
public class TerminalWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(TerminalWebSocketHandler.class);

    private final ConnectionStore store;
    private final SshService sshService;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, TermSession> sessions = new ConcurrentHashMap<>();
    private final ExecutorService io = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "terminal-io");
        t.setDaemon(true);
        return t;
    });

    public TerminalWebSocketHandler(ConnectionStore store, SshService sshService) {
        this.store = store;
        this.sshService = sshService;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession ws) {
        String connId = lastSegment(ws.getUri() == null ? "" : ws.getUri().getPath());
        TermSession ts = new TermSession(ws);
        sessions.put(ws.getId(), ts);
        ConnectionConfig c = store.get(connId);
        if (c == null || !"SSH".equals(c.type)) {
            send(ws, error("SSH 连接不存在"));
            close(ws);
            sessions.remove(ws.getId());
            return;
        }
        io.submit(() -> runTerminal(ts, c));
    }

    private void runTerminal(TermSession ts, ConnectionConfig c) {
        WebSocketSession ws = ts.ws;
        Session session = null;
        ChannelShell channel = null;
        try {
            session = sshService.openSession(c);
            channel = (ChannelShell) session.openChannel("shell");
            channel.setPtyType("xterm-256color");
            channel.setPtySize(120, 30, 0, 0);
            channel.connect(8000);
            ts.session = session;
            ts.channel = channel;
            send(ws, msg("connected", null));
            var reader = new InputStreamReader(channel.getInputStream(), StandardCharsets.UTF_8);
            char[] buf = new char[4096];
            int n;
            while ((n = reader.read(buf)) != -1) {
                send(ws, output(new String(buf, 0, n)));
            }
            send(ws, msg("exit", null));
        } catch (Exception e) {
            log.debug("terminal session ended: {}", Errs.message(e));
            send(ws, error("SSH 连接失败: " + Errs.message(e)));
            close(ws);
        } finally {
            if (channel != null) {
                channel.disconnect();
            }
            if (session != null) {
                session.disconnect();
            }
            sessions.remove(ws.getId());
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession ws, TextMessage message) {
        TermSession ts = sessions.get(ws.getId());
        if (ts == null) {
            return;
        }
        try {
            JsonNode node = mapper.readTree(message.getPayload());
            String type = node.path("type").asText("");
            if ("input".equals(type)) {
                ChannelShell ch = ts.channel;
                if (ch != null && ch.isConnected()) {
                    OutputStream out = ch.getOutputStream();
                    synchronized (ts) {
                        out.write(node.path("data").asText("").getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                }
            } else if ("resize".equals(type)) {
                ChannelShell ch = ts.channel;
                if (ch != null && ch.isConnected()) {
                    int cols = Math.max(20, node.path("cols").asInt(120));
                    int rows = Math.max(5, node.path("rows").asInt(30));
                    ch.setPtySize(cols, rows, 0, 0);
                }
            }
        } catch (Exception e) {
            log.debug("terminal input error: {}", e.getMessage());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession ws, CloseStatus status) {
        TermSession ts = sessions.remove(ws.getId());
        if (ts != null) {
            ts.close();
        }
    }

    @Override
    public void handleTransportError(WebSocketSession ws, Throwable exception) {
        TermSession ts = sessions.remove(ws.getId());
        if (ts != null) {
            ts.close();
        }
    }

    private void send(WebSocketSession ws, Map<String, Object> payload) {
        try {
            if (ws != null && ws.isOpen()) {
                synchronized (ws) {
                    ws.sendMessage(new TextMessage(mapper.writeValueAsString(payload)));
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void close(WebSocketSession ws) {
        try {
            if (ws != null && ws.isOpen()) {
                ws.close();
            }
        } catch (Exception ignored) {
        }
    }

    private static Map<String, Object> msg(String type, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        if (message != null) {
            m.put("message", message);
        }
        return m;
    }

    private static Map<String, Object> output(String data) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "output");
        m.put("data", data);
        return m;
    }

    private static Map<String, Object> error(String message) {
        return msg("error", message);
    }

    private static String lastSegment(String path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        String p = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        int idx = p.lastIndexOf('/');
        return idx >= 0 ? p.substring(idx + 1) : p;
    }

    private static final class TermSession {
        final WebSocketSession ws;
        volatile Session session;
        volatile ChannelShell channel;

        TermSession(WebSocketSession ws) {
            this.ws = ws;
        }

        void close() {
            try {
                if (channel != null) {
                    channel.disconnect();
                }
            } catch (Exception ignored) {
            }
            try {
                if (session != null) {
                    session.disconnect();
                }
            } catch (Exception ignored) {
            }
        }
    }
}
