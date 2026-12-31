package com.opstool.service;

import com.opstool.model.ConnectionConfig;
import com.opstool.store.ConnectionStore;
import com.opstool.util.ApiException;
import com.opstool.util.Errs;
import org.springframework.stereotype.Service;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisCluster;
import redis.clients.jedis.JedisMonitor;
import redis.clients.jedis.JedisSocketFactory;
import redis.clients.jedis.exceptions.JedisConnectionException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import redis.clients.jedis.JedisPubSub;
import redis.clients.jedis.Pipeline;
import redis.clients.jedis.PipelineBase;
import redis.clients.jedis.Response;
import redis.clients.jedis.UnifiedJedis;
import redis.clients.jedis.params.ScanParams;
import redis.clients.jedis.resps.ScanResult;
import redis.clients.jedis.params.SetParams;
import redis.clients.jedis.resps.Tuple;
import redis.clients.jedis.resps.StreamEntry;
import redis.clients.jedis.StreamEntryID;
import redis.clients.jedis.commands.ProtocolCommand;
import redis.clients.jedis.util.SafeEncoder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class RedisService {

    private final ConnectionStore store;
    private final SshService sshService;
    private final java.util.concurrent.ConcurrentHashMap<String, Boolean> clusterModeCache = new java.util.concurrent.ConcurrentHashMap<>();

    public RedisService(ConnectionStore store, SshService sshService) {
        this.store = store;
        this.sshService = sshService;
    }

    private static final ProtocolCommand JSON_GET = () -> SafeEncoder.encode("JSON.GET");
    private static final ProtocolCommand JSON_SET = () -> SafeEncoder.encode("JSON.SET");

    private static String redisErr(Throwable e) {
        String msg = Errs.message(e);
        String hint = Errs.networkHint(e);
        if (hint != null) {
            return hint + (msg == null || msg.isBlank() ? "" : "（" + msg + "）");
        }
        String low = msg == null ? "" : msg.toLowerCase();
        if (low.contains("wrongpass") || low.contains("invalid password") || low.contains("invalid username") || low.contains("noauth")) {
            return "Redis 认证失败，请检查密码或用户名" + (msg == null || msg.isBlank() ? "" : "（" + msg + "）");
        }
        if (low.contains("clusterdown")) {
            return "Redis 集群状态异常，请稍后重试（" + msg + "）";
        }
        return msg;
    }

    private static String normalizeType(String t) {
        if (t == null) {
            return "none";
        }
        String v = t.toLowerCase();
        if ("rejson-rl".equals(v)) {
            return "json";
        }
        return v;
    }

    private static final ProtocolCommand CMD_INFO = () -> SafeEncoder.encode("INFO");

    /** INFO is not exposed on UnifiedJedis, so send it raw (works for standalone and cluster). */
    private static String infoSection(UnifiedJedis j, String section) {
        try {
            return rawToString(j.sendCommand(CMD_INFO, section));
        } catch (Exception e) {
            return "";
        }
    }

    private static String rawToString(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof byte[] b) {
            return new String(b, StandardCharsets.UTF_8);
        }
        return String.valueOf(o);
    }

    private ConnectionConfig redisConn(String connId) {
        ConnectionConfig c = store.get(connId);
        if (c == null) {
            throw new ApiException("连接不存在");
        }
        if (!"REDIS".equals(c.type)) {
            throw new ApiException("不是 Redis 连接");
        }
        return c;
    }

    private static final ProtocolCommand CMD_CLUSTER = () -> SafeEncoder.encode("CLUSTER");

    /** Parse host field: supports "host", "host1:6379,host2:6379,host3:6379" (cluster seeds). */
    private static List<HostAndPort> seedsOf(ConnectionConfig c) {
        List<HostAndPort> out = new ArrayList<>();
        String raw = c.host == null ? "" : c.host.trim();
        for (String part : raw.split("[,;\\s]+")) {
            String t = part.trim();
            if (t.isEmpty()) {
                continue;
            }
            String h = t;
            int p = c.port;
            int i = t.lastIndexOf(':');
            if (i > 0) {
                h = t.substring(0, i);
                try {
                    p = Integer.parseInt(t.substring(i + 1).trim());
                } catch (Exception ex) {
                    p = c.port;
                }
            }
            if (h.startsWith("[") && h.endsWith("]")) {
                h = h.substring(1, h.length() - 1);
            }
            if (!h.isEmpty()) {
                out.add(new HostAndPort(h, p));
            }
        }
        if (out.isEmpty()) {
            out.add(new HostAndPort(raw.isEmpty() ? "127.0.0.1" : raw, c.port));
        }
        return out;
    }

    private boolean isCluster(ConnectionConfig c) {
        List<HostAndPort> seeds = seedsOf(c);
        if (seeds.size() > 1) {
            return true;
        }
        HostAndPort seed = seeds.get(0);
        String key = (c.id == null ? "" : c.id) + "|" + seed.getHost() + ":" + seed.getPort() + "|" + c.host + "|" + c.port + "|" + c.database + "|" + c.updatedAt;
        Boolean cached = clusterModeCache.get(key);
        if (cached != null) {
            return cached;
        }
        Boolean probed = probeClusterMode(c, seed);
        if (probed != null) {
            clusterModeCache.put(key, probed);
            return probed;
        }
        return false;
    }

    /** Probe a single seed: Huawei DCS / cloud cluster endpoints often publish one hostname (or one IP:port) that is actually a cluster node. */
    private Boolean probeClusterMode(ConnectionConfig c, HostAndPort seed) {
        try (Jedis j = new Jedis(seed, baseConfig(c).database(0).build())) {
            String info = "";
            try {
                info = j.info("server");
            } catch (Exception ignore) {
                // fall through to CLUSTER INFO
            }
            if (info != null) {
                String low = info.toLowerCase();
                if (low.contains("redis_mode:cluster")) {
                    return true;
                }
                if (low.contains("redis_mode:standalone")) {
                    return false;
                }
            }
            try {
                String cinfo = j.info("cluster");
                if (cinfo != null && cinfo.contains("cluster_enabled:1")) {
                    return true;
                }
            } catch (Exception ignore) {
                // try raw CLUSTER INFO below
            }
            try {
                String raw = rawToString(j.sendCommand(CMD_CLUSTER, "INFO"));
                if (raw != null && raw.contains("cluster_enabled:1")) {
                    return true;
                }
            } catch (Exception ignore) {
                // fall through
            }
            return false;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean sslOn(ConnectionConfig c) {
        String m = c == null || c.sslMode == null ? "" : c.sslMode.trim().toLowerCase();
        return !m.isEmpty() && !"关闭".equals(m) && !"off".equals(m) && !"false".equals(m) && !"none".equals(m);
    }

    private DefaultJedisClientConfig.Builder baseConfig(ConnectionConfig c) {
        DefaultJedisClientConfig.Builder b = DefaultJedisClientConfig.builder()
                .connectionTimeoutMillis(5000)
                .socketTimeoutMillis(10000)
                .ssl(sslOn(c));
        String pwd = store.password(c);
        if (pwd != null && !pwd.isEmpty()) {
            b.password(pwd);
            if (c.username != null && !c.username.isBlank() && !"default".equals(c.username)) {
                b.user(c.username);
            }
        }
        return b;
    }

    private UnifiedJedis open(ConnectionConfig c) throws Exception {
        return open(c, null);
    }

    /** Socket factory that tunnels the Redis TCP connection through an HTTP CONNECT or SOCKS5 proxy (with optional TLS). */
    private static final class RedisProxySocketFactory implements JedisSocketFactory {
        final String targetHost;
        final int targetPort;
        final String proxyUrl;
        final boolean ssl;
        final int connectTimeout = 6000;
        final int readTimeout = 12000;

        RedisProxySocketFactory(String targetHost, int targetPort, String proxyUrl, boolean ssl) {
            this.targetHost = targetHost;
            this.targetPort = targetPort;
            this.proxyUrl = proxyUrl;
            this.ssl = ssl;
        }

        @Override
        public Socket createSocket() throws JedisConnectionException {
            Socket raw = null;
            try {
                URI u = URI.create(proxyUrl);
                String scheme = u.getScheme() == null ? "http" : u.getScheme().toLowerCase();
                String ph = u.getHost();
                if (ph == null || ph.isBlank()) throw new IllegalArgumentException("代理地址缺少主机名");
                int pp = u.getPort() > 0 ? u.getPort() : (scheme.startsWith("socks") ? 1080 : 80);
                raw = new Socket();
                raw.connect(new InetSocketAddress(ph, pp), connectTimeout);
                raw.setSoTimeout(readTimeout);
                if (scheme.startsWith("socks")) {
                    socks5Connect(raw, u, targetHost, targetPort);
                } else {
                    httpConnect(raw, targetHost, targetPort);
                }
                Socket out = raw;
                if (ssl) {
                    SSLSocket sslSock = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, targetHost, targetPort, true);
                    sslSock.startHandshake();
                    out = sslSock;
                }
                return out;
            } catch (Exception e) {
                if (raw != null) try { raw.close(); } catch (Exception ignore) { /* ignore */ }
                throw new JedisConnectionException("通过代理连接 Redis 失败: " + e.getMessage(), e);
            }
        }

        private void httpConnect(Socket raw, String host, int port) throws Exception {
            OutputStream out = raw.getOutputStream();
            String req = "CONNECT " + host + ":" + port + " HTTP/1.1\r\nHost: " + host + ":" + port + "\r\n\r\n";
            out.write(req.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = raw.getInputStream();
            StringBuilder head = new StringBuilder();
            int state = 0;
            while (state < 4) {
                int b = in.read();
                if (b < 0) throw new IllegalStateException("HTTP 代理提前断开连接");
                head.append((char) b);
                if (b == '\r' && (state == 0 || state == 2)) state++;
                else if (b == '\n' && (state == 1 || state == 3)) state++;
                else state = (b == '\r') ? 1 : 0;
                if (head.length() > 8192) throw new IllegalStateException("HTTP 代理响应头过长");
            }
            String first = head.toString().split("\\r?\\n", 2)[0];
            String[] parts = first.split("\\s+");
            if (parts.length < 2 || !parts[1].startsWith("2")) throw new IllegalStateException("HTTP 代理 CONNECT 失败: " + first);
        }

        private void socks5Connect(Socket raw, URI proxyUri, String host, int port) throws Exception {
            InputStream in = raw.getInputStream();
            OutputStream out = raw.getOutputStream();
            String userInfo = proxyUri.getUserInfo();
            byte[] greeting = userInfo != null && !userInfo.isEmpty() ? new byte[]{5, 2, 0, 2} : new byte[]{5, 1, 0};
            out.write(greeting);
            out.flush();
            int ver = in.read();
            int method = in.read();
            if (ver != 5) throw new IllegalStateException("SOCKS5 代理版本不匹配");
            if (method == 2) {
                if (userInfo == null) throw new IllegalStateException("SOCKS5 代理需要用户名密码");
                String[] up = userInfo.split(":", 2);
                byte[] u = up[0].getBytes(StandardCharsets.UTF_8);
                byte[] p = (up.length > 1 ? up[1] : "").getBytes(StandardCharsets.UTF_8);
                byte[] auth = new byte[3 + u.length + p.length];
                auth[0] = 1; auth[1] = (byte) u.length;
                System.arraycopy(u, 0, auth, 2, u.length);
                auth[2 + u.length] = (byte) p.length;
                System.arraycopy(p, 0, auth, 3 + u.length, p.length);
                out.write(auth); out.flush();
                int av = in.read(); int ast = in.read();
                if (av != 1 || ast != 0) throw new IllegalStateException("SOCKS5 代理认证失败");
            } else if (method != 0) {
                throw new IllegalStateException("SOCKS5 代理不支持认证方式: " + method);
            }
            byte[] hb = host.getBytes(StandardCharsets.UTF_8);
            byte[] req = new byte[5 + hb.length + 2];
            req[0] = 5; req[1] = 1; req[2] = 0; req[3] = 3; req[4] = (byte) hb.length;
            System.arraycopy(hb, 0, req, 5, hb.length);
            req[5 + hb.length] = (byte) ((port >> 8) & 0xff);
            req[6 + hb.length] = (byte) (port & 0xff);
            out.write(req); out.flush();
            int rv = in.read(); int rep = in.read(); in.read(); int atyp = in.read();
            if (rv != 5 || rep != 0) throw new IllegalStateException("SOCKS5 代理连接目标失败，错误码 " + rep);
            int addrLen;
            if (atyp == 1) addrLen = 4;
            else if (atyp == 4) addrLen = 16;
            else if (atyp == 3) addrLen = in.read();
            else throw new IllegalStateException("SOCKS5 代理返回地址类型无效");
            byte[] skip = new byte[addrLen + 2];
            int off = 0;
            while (off < skip.length) {
                int n = in.read(skip, off, skip.length - off);
                if (n < 0) throw new IllegalStateException("SOCKS5 代理提前断开");
                off += n;
            }
        }
    }

    private Socket proxySocket(ConnectionConfig c, HostAndPort target) {
        String proxy = c == null || c.proxyUrl == null ? "" : c.proxyUrl.trim();
        if (proxy.isEmpty()) return null;
        return new RedisProxySocketFactory(target.getHost(), target.getPort(), proxy, sslOn(c)).createSocket();
    }

    private HostAndPort sentinelMasterEndpoint(ConnectionConfig c) {
        String master = c.sentinelMaster == null ? "" : c.sentinelMaster.trim();
        if (master.isEmpty()) return null;
        for (HostAndPort seed : seedsOf(c)) {
            try (Jedis sj = new Jedis(seed, baseConfig(c).database(0).build())) {
                List<String> addr = sj.sentinelGetMasterAddrByName(master);
                if (addr != null && addr.size() >= 2) {
                    return new HostAndPort(addr.get(0), Integer.parseInt(addr.get(1)));
                }
            } catch (Exception ignore) {
                // try next sentinel
            }
        }
        throw new ApiException("Redis Sentinel 无法获取主节点地址（master=" + master + "）");
    }

    private UnifiedJedis open(ConnectionConfig c, Integer dbOverride) throws Exception {
        HostAndPort sentinelMaster = sentinelMasterEndpoint(c);
        if (sentinelMaster != null) {
            int db = 0;
            if (dbOverride != null && dbOverride >= 0) db = dbOverride;
            else if (c.database != null && !c.database.isBlank()) {
                try { db = Integer.parseInt(c.database.trim()); } catch (Exception e) { db = 0; }
            }
            Object[] ep = sshService.endpoint(c);
            // if SSH tunnel is configured, forward to the sentinel-resolved master instead
            HostAndPort hp = sentinelMaster;
            if (c.sshTunnelId != null && !c.sshTunnelId.isBlank()) {
                hp = new HostAndPort(String.valueOf(ep[0]), (Integer) ep[1]);
            }
            return new UnifiedJedis(hp, baseConfig(c).database(db).build());
        }
        List<HostAndPort> seeds = seedsOf(c);
        if (c.proxyUrl != null && !c.proxyUrl.trim().isEmpty() && !isCluster(c)) {
            int db = 0;
            if (dbOverride != null && dbOverride >= 0) db = dbOverride;
            else if (c.database != null && !c.database.isBlank()) {
                try { db = Integer.parseInt(c.database.trim()); } catch (Exception e) { db = 0; }
            }
            Object[] endpoint = sshService.endpoint(c);
            HostAndPort hp = new HostAndPort(String.valueOf(endpoint[0]), (Integer) endpoint[1]);
            return new UnifiedJedis(new RedisProxySocketFactory(hp.getHost(), hp.getPort(), c.proxyUrl.trim(), sslOn(c)),
                    baseConfig(c).ssl(false).database(db).build());
        }
        if (isCluster(c)) {
            // Redis Cluster: multiple seeds, or a single cloud cluster endpoint / hostname that resolves to cluster nodes
            return new JedisCluster(new HashSet<>(seeds), baseConfig(c).database(0).build(), 3);
        }
        int db = 0;
        if (dbOverride != null && dbOverride >= 0) {
            db = dbOverride;
        } else {
            try {
                if (c.database != null && !c.database.isBlank()) {
                    db = Integer.parseInt(c.database.trim());
                }
            } catch (NumberFormatException e) {
                throw new ApiException("Redis DB 序号必须是数字");
            }
        }
        Object[] endpoint = sshService.endpoint(c);
        HostAndPort hp = new HostAndPort(String.valueOf(endpoint[0]), (Integer) endpoint[1]);
        return new UnifiedJedis(hp, baseConfig(c).database(db).build());
    }

    /** Master nodes of a cluster, parsed from CLUSTER NODES (falls back to the configured seeds). */
    private List<HostAndPort> clusterMasters(ConnectionConfig c, UnifiedJedis j) {
        List<HostAndPort> out = new ArrayList<>();
        try {
            String txt = null;
            if (j != null) {
                try {
                    txt = rawToString(j.sendCommand(CMD_CLUSTER, "NODES"));
                } catch (Exception ignore) {
                    txt = null;
                }
            }
            if (txt == null || txt.isBlank()) {
                for (HostAndPort seed : seedsOf(c)) {
                    try (Jedis sj = new Jedis(seed, baseConfig(c).database(0).build())) {
                        txt = rawToString(sj.sendCommand(CMD_CLUSTER, "NODES"));
                        if (txt != null && !txt.isBlank()) {
                            break;
                        }
                    } catch (Exception ignore) {
                        // try next seed
                    }
                }
            }
            if (txt != null) {
                for (String line : txt.split("\\r?\\n")) {
                    String[] p = line.trim().split("\\s+");
                    if (p.length < 3) {
                        continue;
                    }
                    String flags = p[2];
                    if (!flags.contains("master") || flags.contains("fail") || flags.contains("handshake") || flags.contains("noaddr")) {
                        continue;
                    }
                    String addr = p[1];
                    int at = addr.indexOf('@');
                    if (at > 0) {
                        addr = addr.substring(0, at);
                    }
                    int comma = addr.indexOf(',');
                    if (comma > 0) {
                        addr = addr.substring(0, comma);
                    }
                    int i = addr.lastIndexOf(':');
                    if (i <= 0) {
                        continue;
                    }
                    String h = addr.substring(0, i).replace("[", "").replace("]", "");
                    try {
                        out.add(new HostAndPort(h, Integer.parseInt(addr.substring(i + 1))));
                    } catch (Exception ignore) {
                        // skip malformed
                    }
                }
            }
        } catch (Exception ignore) {
            // fall through
        }
        if (out.isEmpty()) {
            out.addAll(seedsOf(c));
        }
        // deterministic order so the "masterIndex:cursor" pagination stays stable across calls
        Map<String, HostAndPort> uniq = new LinkedHashMap<>();
        for (HostAndPort hp : out) {
            uniq.put(hp.getHost() + ":" + hp.getPort(), hp);
        }
        List<HostAndPort> sorted = new ArrayList<>(uniq.values());
        sorted.sort((a, b) -> (a.getHost() + ":" + a.getPort()).compareTo(b.getHost() + ":" + b.getPort()));
        return sorted;
    }

    public Map<String, Object> test(String connId) {
        ConnectionConfig c = redisConn(connId);
        try (UnifiedJedis j = open(c)) {
            String pong = j.ping();
            String version = parseInfo(infoSection(j, "server")).getOrDefault("redis_version", "?");
            Map<String, Object> out = new LinkedHashMap<>();
            String mode = parseInfo(infoSection(j, "server")).getOrDefault("redis_mode", "");
            String extra = (isCluster(c) || "cluster".equalsIgnoreCase(mode)) ? " · 集群模式（" + seedsOf(c).size() + " 个节点）" : "";
            out.put("message", "Redis " + version + " · " + pong + extra);
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("Redis 连接失败: " + redisErr(e));
        }
    }

    public Map<String, Object> info(String connId) {
        return info(connId, null);
    }

    public Map<String, Object> info(String connId, Integer db) {
        ConnectionConfig c = redisConn(connId);
        try (UnifiedJedis j = open(c, db)) {
            Map<String, String> server = parseInfo(infoSection(j, "server"));
            Map<String, String> clients = parseInfo(infoSection(j, "clients"));
            Map<String, String> memory = parseInfo(infoSection(j, "memory"));
            Map<String, String> stats = parseInfo(infoSection(j, "stats"));
            Map<String, String> repl = parseInfo(infoSection(j, "replication"));
            Map<String, String> keyspaceRaw = parseInfo(infoSection(j, "keyspace"));
            List<Map<String, Object>> keyspace = new ArrayList<>();
            boolean cluster = isCluster(c) || "cluster".equalsIgnoreCase(server.getOrDefault("redis_mode", ""));
            Map<String, Long> sumKeys = new LinkedHashMap<>();
            Map<String, Long> sumExpires = new LinkedHashMap<>();
            if (cluster) {
                for (HostAndPort hp : clusterMasters(c, j)) {
                    try (Jedis nj = new Jedis(hp, baseConfig(c).database(0).build())) {
                        Map<String, String> ks = parseInfo(nj.info("keyspace"));
                        for (Map.Entry<String, String> e : ks.entrySet()) {
                            Map<String, String> kv = parseSpaceEntry(e.getValue());
                            sumKeys.merge(e.getKey(), parseLong(kv.get("keys")), Long::sum);
                            sumExpires.merge(e.getKey(), parseLong(kv.get("expires")), Long::sum);
                        }
                    } catch (Exception ignore) {
                        // a single unavailable master should not break the whole overview
                    }
                }
            }
            for (int i = 0; i < 16; i++) {
                String name = "db" + i;
                Map<String, String> kv = parseSpaceEntry(keyspaceRaw.get(name));
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("index", i);
                row.put("name", name);
                if (cluster) {
                    row.put("keys", sumKeys.getOrDefault(name, 0L));
                    row.put("expires", sumExpires.getOrDefault(name, 0L));
                    row.put("avg_ttl", 0L);
                } else {
                    row.put("keys", parseLong(kv.get("keys")));
                    row.put("expires", parseLong(kv.get("expires")));
                    row.put("avg_ttl", parseLong(kv.get("avg_ttl")));
                }
                keyspace.add(row);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("redis_version", server.getOrDefault("redis_version", "?"));
            out.put("redis_mode", cluster ? "cluster" : server.getOrDefault("redis_mode", "standalone"));
            out.put("cluster_mode", cluster);
            out.put("role", cluster ? "master" : repl.getOrDefault("role", "master"));
            out.put("os", server.getOrDefault("os", ""));
            out.put("arch_bits", server.getOrDefault("arch_bits", ""));
            out.put("process_id", server.getOrDefault("process_id", ""));
            out.put("tcp_port", server.getOrDefault("tcp_port", ""));
            out.put("config_file", server.getOrDefault("config_file", ""));
            out.put("uptime_in_days", server.getOrDefault("uptime_in_days", "0"));
            out.put("uptime_in_seconds", server.getOrDefault("uptime_in_seconds", "0"));
            out.put("connected_clients", clients.getOrDefault("connected_clients", "0"));
            out.put("blocked_clients", clients.getOrDefault("blocked_clients", "0"));
            out.put("used_memory_human", memory.getOrDefault("used_memory_human", "?"));
            out.put("used_memory_peak_human", memory.getOrDefault("used_memory_peak_human", "?"));
            out.put("used_memory_rss_human", memory.getOrDefault("used_memory_rss_human", "?"));
            out.put("maxmemory_human", memory.getOrDefault("maxmemory_human", "0B"));
            out.put("maxmemory_policy", memory.getOrDefault("maxmemory_policy", "noeviction"));
            out.put("mem_fragmentation_ratio", memory.getOrDefault("mem_fragmentation_ratio", ""));
            out.put("total_connections_received", stats.getOrDefault("total_connections_received", "0"));
            out.put("total_commands_processed", stats.getOrDefault("total_commands_processed", "0"));
            out.put("instantaneous_ops_per_sec", stats.getOrDefault("instantaneous_ops_per_sec", "0"));
            out.put("expired_keys", stats.getOrDefault("expired_keys", "0"));
            out.put("evicted_keys", stats.getOrDefault("evicted_keys", "0"));
            out.put("keyspace_hits", stats.getOrDefault("keyspace_hits", "0"));
            out.put("keyspace_misses", stats.getOrDefault("keyspace_misses", "0"));
            out.put("total_net_input_bytes", stats.getOrDefault("total_net_input_bytes", "0"));
            out.put("total_net_output_bytes", stats.getOrDefault("total_net_output_bytes", "0"));
            if (cluster) {
                long total = 0;
                for (Map<String, Object> row : keyspace) {
                    if ("db0".equals(row.get("name"))) {
                        total = ((Number) row.get("keys")).longValue();
                    }
                }
                out.put("total_keys", total);
            } else {
                out.put("total_keys", j.dbSize());
            }
            out.put("keyspace", keyspace);
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("获取 Redis 信息失败: " + redisErr(e));
        }
    }

    private static Map<String, String> parseSpaceEntry(String v) {
        Map<String, String> m = new LinkedHashMap<>();
        if (v == null || v.isBlank()) {
            return m;
        }
        for (String part : v.split(",")) {
            int i = part.indexOf('=');
            if (i > 0) {
                m.put(part.substring(0, i).trim(), part.substring(i + 1).trim());
            }
        }
        return m;
    }

    private static long parseLong(String v) {
        try {
            return Long.parseLong(v == null ? "" : v.trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    public Map<String, Object> scan(String connId, String pattern, String cursor, int limit) {
        return scan(connId, pattern, cursor, limit, null);
    }

    public Map<String, Object> scan(String connId, String pattern, String cursor, int limit, Integer db) {
        return scan(connId, pattern, cursor, limit, db, null, false);
    }

    public Map<String, Object> scan(String connId, String pattern, String cursor, int limit, Integer db, String typeFilter, boolean ttlOnly) {
        ConnectionConfig c = redisConn(connId);
        String pat = (pattern == null || pattern.isEmpty()) ? "*" : pattern;
        String cur = (cursor == null || cursor.isEmpty()) ? "0" : cursor;
        int target = Math.max(1, Math.min(limit, 2000));
        if (isCluster(c)) {
            return clusterScan(c, pat, cur, target, typeFilter, ttlOnly);
        }
        try (UnifiedJedis j = open(c, db)) {
            ScanParams params = new ScanParams().match(pat).count(Math.max(100, target));
            Set<String> keys = new LinkedHashSet<>();
            String next = cur;
            int rounds = 0;
            do {
                ScanResult<String> res = j.scan(next, params);
                keys.addAll(res.getResult());
                next = res.getCursor();
                rounds++;
            } while (!"0".equals(next) && keys.size() < target && rounds < 10);
            List<String> keyList = new ArrayList<>(keys);
            List<Map<String, Object>> items = new ArrayList<>();
            if (!keyList.isEmpty()) {
                PipelineBase p = j.pipelined();
                Map<String, Response<String>> types = new LinkedHashMap<>();
                for (String k : keyList) {
                    types.put(k, p.type(k));
                }
                p.sync();
                for (String k : keyList) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("key", k);
                    m.put("type", normalizeType(types.get(k).get()));
                    items.add(m);
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("keys", filterScanItems(j, items, typeFilter, ttlOnly));
            out.put("cursor", next);
            out.put("finished", "0".equals(next));
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("SCAN 失败: " + redisErr(e));
        }
    }

    private List<Map<String, Object>> filterScanItems(UnifiedJedis j, List<Map<String, Object>> items, String typeFilter, boolean ttlOnly) {
        String tf = typeFilter == null ? "" : typeFilter.trim().toLowerCase();
        if (tf.isEmpty() && !ttlOnly) return items;
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> item : items) {
            String t = String.valueOf(item.get("type") == null ? "" : item.get("type")).toLowerCase();
            if (!tf.isEmpty() && !tf.equals(t)) continue;
            if (ttlOnly) {
                try {
                    long ttl = j.ttl(String.valueOf(item.get("key")));
                    item.put("ttl", ttl);
                    if (ttl < 0) continue;
                } catch (Exception e) {
                    continue;
                }
            }
            out.add(item);
        }
        return out;
    }

    /**
     * Scan every master of a Redis Cluster. The opaque cursor is "<masterIndex>:<nodeCursor>".
     */
    private Map<String, Object> clusterScan(ConnectionConfig c, String pat, String cur, int target, String typeFilter, boolean ttlOnly) {
        List<HostAndPort> masters;
        try (UnifiedJedis jc = open(c, 0)) {
            masters = clusterMasters(c, jc);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("连接 Redis 集群失败: " + redisErr(e), redisErr(e));
        }
        int nodeIdx = 0;
        String nodeCur = "0";
        if (cur.contains(":")) {
            String[] parts = cur.split(":", 2);
            try {
                nodeIdx = Math.max(0, Integer.parseInt(parts[0]));
                nodeCur = parts[1] == null || parts[1].isEmpty() ? "0" : parts[1];
            } catch (Exception ignore) {
                nodeIdx = 0;
                nodeCur = "0";
            }
        } else if (!"0".equals(cur)) {
            nodeIdx = 0;
            nodeCur = cur;
        }
        ScanParams params = new ScanParams().match(pat).count(Math.max(100, target));
        List<Map<String, Object>> items = new ArrayList<>();
        boolean finished = false;
        int guard = 0;
        int okNodes = 0;
        String lastErr = null;
        while (nodeIdx < masters.size() && items.size() < target && guard++ < 64) {
            HostAndPort hp = masters.get(nodeIdx);
            try (Jedis j = new Jedis(hp, baseConfig(c).database(0).build())) {
                String next = nodeCur;
                Set<String> keys = new LinkedHashSet<>();
                int rounds = 0;
                do {
                    ScanResult<String> res = j.scan(next, params);
                    keys.addAll(res.getResult());
                    next = res.getCursor();
                    rounds++;
                } while (!"0".equals(next) && keys.size() < target && rounds < 10);
                List<String> keyList = new ArrayList<>(keys);
                if (!keyList.isEmpty()) {
                    Pipeline p = j.pipelined();
                    Map<String, Response<String>> types = new LinkedHashMap<>();
                    for (String k : keyList) {
                        types.put(k, p.type(k));
                    }
                    p.sync();
                    for (String k : keyList) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("key", k);
                        m.put("type", normalizeType(types.get(k).get()));
                        items.add(m);
                    }
                }
                okNodes++;
                if ("0".equals(next)) {
                    nodeIdx++;
                    nodeCur = "0";
                } else {
                    nodeCur = next;
                }
            } catch (Exception e) {
                // skip a broken master but still return keys gathered from others
                lastErr = redisErr(e);
                nodeIdx++;
                nodeCur = "0";
            }
        }
        if (okNodes == 0) {
            throw new ApiException("连接 Redis 集群失败，请检查网络后重试" + (lastErr == null ? "" : "：" + lastErr), lastErr);
        }
        if (nodeIdx >= masters.size()) {
            finished = true;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> filtered = items;
        if ((typeFilter != null && !typeFilter.trim().isEmpty()) || ttlOnly) {
            try (UnifiedJedis jf = open(c, 0)) {
                filtered = filterScanItems(jf, items, typeFilter, ttlOnly);
            } catch (Exception ignore) {
                filtered = items;
            }
        }
        out.put("keys", filtered);
        out.put("cursor", finished ? "0" : (nodeIdx + ":" + nodeCur));
        out.put("finished", finished);
        out.put("cluster", true);
        return out;
    }

    public Map<String, Object> detail(String connId, String key) {
        return detail(connId, key, null);
    }

    public Map<String, Object> detail(String connId, String key, Integer db) {
        ConnectionConfig c = redisConn(connId);
        try (UnifiedJedis j = open(c, db)) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("key", key);
            String type = normalizeType(j.type(key));
            out.put("type", type);
            if ("none".equals(type)) {
                out.put("exists", false);
                return out;
            }
            out.put("exists", true);
            out.put("ttl", j.ttl(key));
            switch (type) {
                case "string" -> {
                    out.put("value", j.get(key));
                    out.put("size", j.strlen(key));
                }
                case "hash" -> {
                    Map<String, String> h = j.hgetAll(key);
                    List<Map<String, Object>> rows = new ArrayList<>();
                    for (Map.Entry<String, String> e : h.entrySet()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("field", e.getKey());
                        row.put("value", e.getValue());
                        rows.add(row);
                    }
                    out.put("value", rows);
                    out.put("size", j.hlen(key));
                }
                case "list" -> {
                    out.put("value", j.lrange(key, 0, 199));
                    out.put("size", j.llen(key));
                }
                case "set" -> {
                    ScanResult<String> res = j.sscan(key, "0", new ScanParams().count(200));
                    out.put("value", res.getResult());
                    out.put("size", j.scard(key));
                }
                case "zset" -> {
                    List<Tuple> tuples = j.zrangeWithScores(key, 0, 199);
                    List<Map<String, Object>> rows = new ArrayList<>();
                    int rank = 1;
                    for (Tuple t : tuples) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("rank", rank++);
                        row.put("member", t.getElement());
                        row.put("score", t.getScore());
                        rows.add(row);
                    }
                    out.put("value", rows);
                    out.put("size", j.zcard(key));
                }
                case "stream" -> {
                    List<StreamEntry> entries = j.xrange(key, "-", "+", 200);
                    List<Map<String, Object>> rows = new ArrayList<>();
                    for (StreamEntry e : entries) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("id", e.getID() == null ? "" : e.getID().toString());
                        List<Map<String, String>> fields = new ArrayList<>();
                        if (e.getFields() != null) {
                            for (Map.Entry<String, String> f : e.getFields().entrySet()) {
                                Map<String, String> fv = new LinkedHashMap<>();
                                fv.put("field", f.getKey());
                                fv.put("value", f.getValue());
                                fields.add(fv);
                            }
                        }
                        row.put("fields", fields);
                        rows.add(row);
                    }
                    out.put("value", rows);
                    out.put("size", j.xlen(key));
                }
                case "json" -> {
                    String js;
                    try {
                        js = rawToString(j.sendCommand(JSON_GET, key));
                    } catch (Exception ex) {
                        String m = String.valueOf(Errs.message(ex)).toLowerCase();
                        if (m.contains("unknown command")) {
                            throw new ApiException("当前 Redis 服务器未加载 RedisJSON 模块，无法读取 JSON 类型 Key", Errs.message(ex));
                        }
                        throw ex;
                    }
                    out.put("value", js == null ? "" : js);
                    out.put("size", js == null ? 0 : js.getBytes(StandardCharsets.UTF_8).length);
                }
                default -> out.put("value", null);
            }
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(redisErr(e));
        }
    }

    public void setString(String connId, String key, String value) {
        setString(connId, key, value, null);
    }

    public void setString(String connId, String key, String value, Integer db) {
        ConnectionConfig c = redisConn(connId);
        try (UnifiedJedis j = open(c, db)) {
            j.set(key, value == null ? "" : value, SetParams.setParams().keepttl());
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("保存失败: " + redisErr(e));
        }
    }

    public void delete(String connId, String key) {
        delete(connId, key, null);
    }

    public void delete(String connId, String key, Integer db) {
        ConnectionConfig c = redisConn(connId);
        try (UnifiedJedis j = open(c, db)) {
            j.del(key);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("删除失败: " + redisErr(e));
        }
    }

    // ==================== key editing ====================

    public void renameKey(String connId, String key, String newKey, Integer db) {
        ConnectionConfig c = redisConn(connId);
        if (key == null || key.isBlank() || newKey == null || newKey.isBlank()) {
            throw new ApiException("Key 名称不能为空");
        }
        if (key.equals(newKey)) {
            return;
        }
        try (UnifiedJedis j = open(c, db)) {
            if (!j.exists(key)) {
                throw new ApiException("Key 不存在或已过期: " + key);
            }
            if (j.exists(newKey)) {
                throw new ApiException("目标 Key 已存在: " + newKey);
            }
            j.renamenx(key, newKey);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("重命名 Key 失败: " + redisErr(e));
        }
    }

    /** ttl > 0: set expire; ttl <= 0: persist (never expire). Returns the resulting ttl. */
    public long setExpire(String connId, String key, long ttl, Integer db) {
        ConnectionConfig c = redisConn(connId);
        if (key == null || key.isBlank()) {
            throw new ApiException("Key 不能为空");
        }
        if (ttl > 0 && ttl > 2147483647L * 100L) {
            throw new ApiException("TTL 过大");
        }
        try (UnifiedJedis j = open(c, db)) {
            if (!j.exists(key)) {
                throw new ApiException("Key 不存在或已过期: " + key);
            }
            long out;
            if (ttl <= 0) {
                j.persist(key);
                out = j.ttl(key);
            } else {
                j.expire(key, ttl);
                out = j.ttl(key);
            }
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("设置 TTL 失败: " + redisErr(e));
        }
    }

    public void createKey(String connId, String key, String type, String value, String field, String score, long ttl, Integer db) {
        ConnectionConfig c = redisConn(connId);
        if (key == null || key.isBlank()) {
            throw new ApiException("Key 名称不能为空");
        }
        String t = type == null ? "string" : type.trim().toLowerCase();
        try (UnifiedJedis j = open(c, db)) {
            if (j.exists(key)) {
                throw new ApiException("Key 已存在: " + key);
            }
            switch (t) {
                case "string" -> j.set(key, value == null ? "" : value);
                case "hash" -> {
                    String f = (field == null || field.isEmpty()) ? "field" : field;
                    j.hset(key, f, value == null ? "" : value);
                }
                case "list" -> j.rpush(key, value == null ? "" : value);
                case "set" -> j.sadd(key, value == null ? "" : value);
                case "zset" -> {
                    double sc;
                    try {
                        sc = Double.parseDouble(score == null || score.isBlank() ? "0" : score.trim());
                    } catch (NumberFormatException e) {
                        throw new ApiException("分数必须是数字");
                    }
                    j.zadd(key, sc, value == null ? "" : value);
                }
                case "stream" -> {
                    String f = (field == null || field.isBlank()) ? "field" : field;
                    Map<String, String> m = new LinkedHashMap<>();
                    m.put(f, value == null ? "" : value);
                    j.xadd(key, StreamEntryID.NEW_ENTRY, m);
                }
                case "json" -> {
                    String js = (value == null || value.isBlank()) ? "{}" : value.trim();
                    try {
                        j.sendCommand(JSON_SET, key, "$", js);
                    } catch (Exception ex) {
                        String m = String.valueOf(Errs.message(ex)).toLowerCase();
                        if (m.contains("unknown command")) {
                            throw new ApiException("当前 Redis 服务器未加载 RedisJSON 模块，无法创建 JSON 类型 Key", Errs.message(ex));
                        }
                        throw new ApiException("JSON 格式错误: " + Errs.message(ex), Errs.message(ex));
                    }
                }
                default -> throw new ApiException("不支持的 Key 类型: " + t);
            }
            if (ttl > 0) {
                j.expire(key, ttl);
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("新建 Key 失败: " + redisErr(e));
        }
    }

    public void saveHash(String connId, String key, List<Map<String, Object>> set, List<String> del, Integer db) {
        ConnectionConfig c = redisConn(connId);
        try (UnifiedJedis j = open(c, db)) {
            if (del != null) {
                for (String f : del) {
                    if (f != null && !f.isEmpty()) {
                        j.hdel(key, f);
                    }
                }
            }
            if (set != null) {
                for (Map<String, Object> row : set) {
                    String f = row.get("field") == null ? "" : String.valueOf(row.get("field"));
                    String v = row.get("value") == null ? "" : String.valueOf(row.get("value"));
                    if (!f.isEmpty()) {
                        j.hset(key, f, v);
                    }
                }
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("保存 Hash 失败: " + redisErr(e));
        }
    }

    public void listOp(String connId, String key, String op, long index, String value, String side, Integer db) {
        ConnectionConfig c = redisConn(connId);
        try (UnifiedJedis j = open(c, db)) {
            switch (op == null ? "" : op) {
                case "pushLeft" -> j.lpush(key, value == null ? "" : value);
                case "pushRight" -> j.rpush(key, value == null ? "" : value);
                case "set" -> {
                    if (index < 0) {
                        throw new ApiException("列表索引无效");
                    }
                    j.lset(key, index, value == null ? "" : value);
                }
                case "remove" -> {
                    if (index < 0) {
                        throw new ApiException("列表索引无效");
                    }
                    String v = j.lindex(key, index);
                    if (v != null) {
                        j.lrem(key, 1, v);
                    }
                }
                default -> throw new ApiException("不支持的操作: " + op);
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("修改 List 失败: " + redisErr(e));
        }
    }

    public void saveSet(String connId, String key, List<String> add, List<String> del, Integer db) {
        ConnectionConfig c = redisConn(connId);
        try (UnifiedJedis j = open(c, db)) {
            if (del != null) {
                for (String m : del) {
                    if (m != null) {
                        j.srem(key, m);
                    }
                }
            }
            if (add != null) {
                for (String m : add) {
                    if (m != null) {
                        j.sadd(key, m);
                    }
                }
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("保存 Set 失败: " + redisErr(e));
        }
    }

    public void saveJson(String connId, String key, String value, Integer db) {
        ConnectionConfig c = redisConn(connId);
        if (key == null || key.isBlank()) {
            throw new ApiException("Key 不能为空");
        }
        if (value == null || value.trim().isEmpty()) {
            throw new ApiException("JSON 内容不能为空");
        }
        try (UnifiedJedis j = open(c, db)) {
            try {
                j.sendCommand(JSON_SET, key, "$", value.trim());
            } catch (Exception ex) {
                String m = String.valueOf(Errs.message(ex)).toLowerCase();
                if (m.contains("unknown command")) {
                    throw new ApiException("当前 Redis 服务器未加载 RedisJSON 模块，无法保存 JSON 类型 Key", Errs.message(ex));
                }
                throw new ApiException("保存 JSON 失败（请检查 JSON 格式）: " + Errs.message(ex), Errs.message(ex));
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("保存 JSON 失败: " + redisErr(e));
        }
    }

    public void streamAdd(String connId, String key, List<Map<String, Object>> fields, Integer db) {
        ConnectionConfig c = redisConn(connId);
        if (key == null || key.isBlank()) {
            throw new ApiException("Key 不能为空");
        }
        Map<String, String> m = new LinkedHashMap<>();
        if (fields != null) {
            for (Map<String, Object> row : fields) {
                String f = row.get("field") == null ? "" : String.valueOf(row.get("field")).trim();
                if (!f.isEmpty()) {
                    m.put(f, row.get("value") == null ? "" : String.valueOf(row.get("value")));
                }
            }
        }
        if (m.isEmpty()) {
            throw new ApiException("至少填写一个字段");
        }
        try (UnifiedJedis j = open(c, db)) {
            j.xadd(key, StreamEntryID.NEW_ENTRY, m);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("新增 Stream 记录失败: " + redisErr(e));
        }
    }

    public void streamDel(String connId, String key, List<String> ids, Integer db) {
        ConnectionConfig c = redisConn(connId);
        if (key == null || key.isBlank()) {
            throw new ApiException("Key 不能为空");
        }
        if (ids == null || ids.isEmpty()) {
            return;
        }
        try (UnifiedJedis j = open(c, db)) {
            StreamEntryID[] arr = new StreamEntryID[ids.size()];
            for (int i = 0; i < ids.size(); i++) {
                try {
                    arr[i] = new StreamEntryID(String.valueOf(ids.get(i)));
                } catch (Exception ex) {
                    throw new ApiException("Stream 记录 ID 无效: " + ids.get(i));
                }
            }
            j.xdel(key, arr);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("删除 Stream 记录失败: " + redisErr(e));
        }
    }

    public void saveZset(String connId, String key, List<Map<String, Object>> add, List<String> del, Integer db) {
        ConnectionConfig c = redisConn(connId);
        try (UnifiedJedis j = open(c, db)) {
            if (del != null) {
                for (String m : del) {
                    if (m != null) {
                        j.zrem(key, m);
                    }
                }
            }
            if (add != null) {
                for (Map<String, Object> row : add) {
                    String m = row.get("member") == null ? "" : String.valueOf(row.get("member"));
                    if (m.isEmpty()) {
                        continue;
                    }
                    double sc;
                    try {
                        sc = Double.parseDouble(String.valueOf(row.get("score")).trim());
                    } catch (Exception ex) {
                        throw new ApiException("分数必须是数字: " + row.get("score"));
                    }
                    j.zadd(key, sc, m);
                }
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("保存 ZSet 失败: " + redisErr(e));
        }
    }

    // ==================== raw command console ====================

    private static final java.util.regex.Pattern MOVED_PATTERN = java.util.regex.Pattern.compile("(?:MOVED|ASK)\\s+\\d+\\s+([^\\s:]+):(\\d+)");

    /** Split a command line into arguments, honoring single/double quotes. */
    private static List<String> splitCommand(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;
        boolean started = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (inSingle) {
                if (ch == '\'') {
                    inSingle = false;
                } else {
                    cur.append(ch);
                }
            } else if (inDouble) {
                if (ch == '\\' && i + 1 < line.length()) {
                    cur.append(line.charAt(++i));
                } else if (ch == '"') {
                    inDouble = false;
                } else {
                    cur.append(ch);
                }
            } else if (ch == '\'') {
                inSingle = true;
                started = true;
            } else if (ch == '"') {
                inDouble = true;
                started = true;
            } else if (Character.isWhitespace(ch)) {
                if (cur.length() > 0 || started) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    started = false;
                }
            } else {
                cur.append(ch);
            }
        }
        if (cur.length() > 0 || started) {
            out.add(cur.toString());
        }
        return out;
    }

    private static Object normalizeReply(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof byte[] b) {
            return new String(b, StandardCharsets.UTF_8);
        }
        if (o instanceof List<?> l) {
            List<Object> r = new ArrayList<>();
            for (Object x : l) {
                r.add(normalizeReply(x));
            }
            return r;
        }
        if (o instanceof Map<?, ?> mp) {
            Map<String, Object> r = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : mp.entrySet()) {
                r.put(String.valueOf(normalizeReply(e.getKey())), normalizeReply(e.getValue()));
            }
            return r;
        }
        if (o instanceof Number || o instanceof Boolean || o instanceof String) {
            return o;
        }
        return String.valueOf(o);
    }

    private static String replyType(Object o) {
        if (o == null) {
            return "nil";
        }
        if (o instanceof List<?> || o instanceof Map<?, ?>) {
            return "array";
        }
        if (o instanceof Number) {
            return "integer";
        }
        return "string";
    }

    /** Execute one raw Redis command (redis-cli style) and return a console-friendly result. */
    /** 慢查询日志（SLOWLOG GET n）。 */
    public Map<String, Object> slowLog(String connId, int count) {
        int n = Math.max(1, Math.min(128, count <= 0 ? 20 : count));
        Map<String, Object> r = command(connId, "SLOWLOG GET " + n, 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", r.get("ok"));
        out.put("error", r.getOrDefault("error", ""));
        out.put("items", r.get("result"));
        return out;
    }

    /** 集群节点与集群信息。 */
    public Map<String, Object> clusterStatus(String connId) {
        ConnectionConfig c = redisConn(connId);
        Map<String, Object> nodes = command(connId, "CLUSTER NODES", 0);
        Map<String, Object> info = command(connId, "CLUSTER INFO", 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", nodes.get("ok"));
        out.put("error", nodes.getOrDefault("error", ""));
        out.put("nodes", nodes.get("result"));
        out.put("info", info.get("result"));
        out.put("cluster", isCluster(c));
        return out;
    }

    /** 大 key 扫描：扫描最多 2000 个 key，用 MEMORY USAGE 排序取 Top N。 */
    public Map<String, Object> bigKeys(String connId, Integer db, int count) {
        int topN = Math.max(1, Math.min(100, count <= 0 ? 10 : count));
        java.util.Map<String, String> keyTypes = new LinkedHashMap<>();
        String cursor = "0";
        int pages = 0;
        try {
            do {
                Map<String, Object> page = scan(connId, "*", cursor, 1000, db);
                if (page.get("keys") instanceof List<?> list) {
                    for (Object o : list) {
                        if (o instanceof Map<?, ?> m) {
                            String k = m.get("key") == null ? "" : String.valueOf(m.get("key"));
                            if (!k.isEmpty()) {
                                keyTypes.putIfAbsent(k, m.get("type") == null ? "" : String.valueOf(m.get("type")));
                            }
                        }
                    }
                }
                cursor = String.valueOf(page.getOrDefault("cursor", "0"));
                pages++;
            } while (!"0".equals(cursor) && pages < 4 && keyTypes.size() < 2000);
        } catch (ApiException e) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", false);
            out.put("error", e.getMessage());
            out.put("items", new ArrayList<>());
            return out;
        }
        List<Map<String, Object>> all = new ArrayList<>();
        for (Map.Entry<String, String> e : keyTypes.entrySet()) {
            String key = e.getKey();
            long bytes = -1;
            try {
                String quoted = "\"" + key.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
                Map<String, Object> r = command(connId, "MEMORY USAGE " + quoted, db);
                if (Boolean.TRUE.equals(r.get("ok"))) {
                    try {
                        bytes = Long.parseLong(String.valueOf(r.get("result")).trim());
                    } catch (Exception ignore) {
                        bytes = -1;
                    }
                }
                if (bytes < 0) {
                    bytes = fallbackKeyBytes(connId, key, e.getValue(), quoted, db);
                }
            } catch (Exception ignore) {
                // keep -1
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", key);
            item.put("type", e.getValue());
            item.put("bytes", bytes);
            all.add(item);
        }
        all.sort((a, b) -> Long.compare(longOf(b.get("bytes")), longOf(a.get("bytes"))));
        List<Map<String, Object>> top = new ArrayList<>(all.subList(0, Math.min(topN, all.size())));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("scanned", keyTypes.size());
        out.put("items", top);
        return out;
    }

    private long fallbackKeyBytes(String connId, String key, String type, String quotedKey, Integer db) {
        String t = type == null ? "" : type.toLowerCase(java.util.Locale.ROOT);
        String cmd;
        switch (t) {
            case "string": cmd = "STRLEN " + quotedKey; break;
            case "hash": cmd = "HLEN " + quotedKey; break;
            case "list": cmd = "LLEN " + quotedKey; break;
            case "set": cmd = "SCARD " + quotedKey; break;
            case "zset": cmd = "ZCARD " + quotedKey; break;
            case "stream": cmd = "XLEN " + quotedKey; break;
            default: return -1;
        }
        Map<String, Object> r = command(connId, cmd, db);
        if (!Boolean.TRUE.equals(r.get("ok"))) {
            return -1;
        }
        try {
            long n = Long.parseLong(String.valueOf(r.get("result")).trim());
            return n;
        } catch (Exception e) {
            return -1;
        }
    }

    private static long longOf(Object o) {
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return -1L;
        }
    }

    /** 批量删除 key。 */
    public Map<String, Object> batchDelete(String connId, List<String> keys, Integer db) {
        int deleted = 0;
        List<Map<String, Object>> failed = new ArrayList<>();
        for (String k : keys == null ? List.<String>of() : keys) {
            String key = k == null ? "" : k.trim();
            if (key.isEmpty()) {
                continue;
            }
            try {
                delete(connId, key, db);
                deleted++;
            } catch (Exception e) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("key", key);
                f.put("error", redisErr(e));
                failed.add(f);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", failed.isEmpty());
        out.put("deleted", deleted);
        out.put("failed", failed);
        return out;
    }

    public Map<String, Object> command(String connId, String rawCmd, Integer db) {
        ConnectionConfig c = redisConn(connId);
        List<String> args = splitCommand(rawCmd == null ? "" : rawCmd.trim());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("command", rawCmd == null ? "" : rawCmd.trim());
        if (args.isEmpty()) {
            out.put("ok", false);
            out.put("error", "请输入 Redis 命令");
            return out;
        }
        String name = args.get(0);
        String[] rest = args.subList(1, args.size()).toArray(new String[0]);
        ProtocolCommand cmd = () -> SafeEncoder.encode(name);
        long start = System.currentTimeMillis();
        try {
            Object res;
            if (isCluster(c)) {
                res = execClusterRaw(c, cmd, rest);
            } else {
                try (UnifiedJedis j = open(c, db)) {
                    res = j.sendCommand(cmd, rest);
                }
            }
            out.put("ok", true);
            out.put("result", normalizeReply(res));
            out.put("replyType", replyType(normalizeReply(res)));
            out.put("elapsedMs", System.currentTimeMillis() - start);
            return out;
        } catch (Exception e) {
            String raw = redisErr(e);
            String hint = Errs.networkHint(e);
            out.put("ok", false);
            out.put("error", hint != null ? hint + "（" + raw + "）" : raw);
            out.put("elapsedMs", System.currentTimeMillis() - start);
            return out;
        }
    }

    /** Cluster console: try through the cluster client, then follow MOVED / ASK redirects manually. */
    private Object execClusterRaw(ConnectionConfig c, ProtocolCommand cmd, String[] rest) throws Exception {
        String firstError = null;
        try (UnifiedJedis jc = open(c, 0)) {
            try {
                return jc.sendCommand(cmd, rest);
            } catch (Exception e) {
                firstError = String.valueOf(e.getMessage());
                java.util.regex.Matcher m = MOVED_PATTERN.matcher(firstError);
                if (!m.find()) {
                    throw e;
                }
                boolean ask = firstError.contains("ASK ");
                String host = m.group(1);
                int port = Integer.parseInt(m.group(2));
                try (Jedis nj = new Jedis(new HostAndPort(host, port), baseConfig(c).database(0).build())) {
                    if (ask) {
                        try {
                            nj.sendCommand(() -> SafeEncoder.encode("ASKING"));
                        } catch (Exception ignore) {
                            // ASK without ASKING may still work on some proxies
                        }
                    }
                    return nj.sendCommand(cmd, rest);
                }
            }
        }
    }

    private static Map<String, String> parseInfo(String info) {
        Map<String, String> map = new LinkedHashMap<>();
        if (info == null) {
            return map;
        }
        for (String line : info.split("\r?\n")) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            int idx = line.indexOf(':');
            if (idx > 0) {
                map.put(line.substring(0, idx).trim(), line.substring(idx + 1).trim());
            }
        }
        return map;
    }

    // ==================== 分段加载 / 内存 / 导入导出 / PubSub / Monitor ====================

    @SuppressWarnings("unchecked")
    public Map<String, Object> collectionPage(String connId, String key, Integer db, String type, String cursor,
                                              String search, int limit) {
        ConnectionConfig c = redisConn(connId);
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? 100 : limit, 500));
        String cur = cursor == null || cursor.isEmpty() ? "0" : cursor;
        String kw = search == null ? "" : search.trim().replace("*", "\\*").replace("?", "\\?");
        try (UnifiedJedis j = open(c, db)) {
            String t = (type == null || type.isBlank()) ? normalizeType(j.type(key)) : type.toLowerCase();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("key", key);
            out.put("type", t);
            out.put("ttl", j.ttl(key));
            ScanParams sp = new ScanParams().count(Math.max(100, safeLimit * 2));
            if (!kw.isEmpty()) sp.match("*" + kw + "*");
            switch (t) {
                case "hash" -> {
                    ScanResult<Map.Entry<String, String>> res = j.hscan(key, cur, sp);
                    List<Map<String, Object>> rows = new ArrayList<>();
                    for (Map.Entry<String, String> e : res.getResult()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("field", e.getKey());
                        row.put("value", e.getValue());
                        rows.add(row);
                    }
                    out.put("size", j.hlen(key));
                    out.put("rows", rows);
                    out.put("cursor", res.getCursor());
                    out.put("finished", "0".equals(res.getCursor()));
                }
                case "set" -> {
                    ScanResult<String> res = j.sscan(key, cur, sp);
                    List<Map<String, Object>> rows = new ArrayList<>();
                    for (String m : res.getResult()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("member", m);
                        rows.add(row);
                    }
                    out.put("size", j.scard(key));
                    out.put("rows", rows);
                    out.put("cursor", res.getCursor());
                    out.put("finished", "0".equals(res.getCursor()));
                }
                case "zset" -> {
                    ScanResult<Tuple> res = j.zscan(key, cur, sp);
                    List<Map<String, Object>> rows = new ArrayList<>();
                    for (Tuple tp : res.getResult()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("member", tp.getElement());
                        row.put("score", tp.getScore());
                        rows.add(row);
                    }
                    out.put("size", j.zcard(key));
                    out.put("rows", rows);
                    out.put("cursor", res.getCursor());
                    out.put("finished", "0".equals(res.getCursor()));
                }
                case "list" -> {
                    int offset = 0;
                    try { offset = Math.max(0, Integer.parseInt(cur)); } catch (Exception ignore) { offset = 0; }
                    long size = j.llen(key);
                    List<String> vals;
                    if (!kw.isEmpty()) {
                        List<String> all = j.lrange(key, 0, 4999);
                        vals = new ArrayList<>();
                        for (String v : all) if (v != null && v.toLowerCase().contains(kw.toLowerCase())) vals.add(v);
                        int from = Math.min(offset, vals.size());
                        int to = Math.min(vals.size(), from + safeLimit);
                        List<Map<String, Object>> rows = new ArrayList<>();
                        for (int i = from; i < to; i++) {
                            Map<String, Object> row = new LinkedHashMap<>();
                            row.put("index", i);
                            row.put("value", vals.get(i));
                            rows.add(row);
                        }
                        out.put("size", vals.size());
                        out.put("rows", rows);
                        out.put("cursor", String.valueOf(to));
                        out.put("finished", to >= vals.size());
                    } else {
                        vals = j.lrange(key, offset, offset + safeLimit - 1);
                        List<Map<String, Object>> rows = new ArrayList<>();
                        for (int i = 0; i < vals.size(); i++) {
                            Map<String, Object> row = new LinkedHashMap<>();
                            row.put("index", offset + i);
                            row.put("value", vals.get(i));
                            rows.add(row);
                        }
                        out.put("size", size);
                        out.put("rows", rows);
                        out.put("cursor", String.valueOf(offset + vals.size()));
                        out.put("finished", offset + vals.size() >= size || vals.isEmpty());
                    }
                }
                case "stream" -> {
                    String start = "-";
                    if (!"0".equals(cur) && !cur.isEmpty()) start = "(" + cur;
                    long size = j.xlen(key);
                    List<StreamEntry> entries;
                    try {
                        entries = j.xrange(key, start, "+", safeLimit);
                    } catch (Exception ex) {
                        entries = j.xrange(key, "-", "+", Math.min(500, safeLimit * 2));
                    }
                    List<Map<String, Object>> rows = new ArrayList<>();
                    String lastId = cur;
                    for (StreamEntry e : entries) {
                        if (!kw.isEmpty()) {
                            String all = e.getFields() == null ? "" : e.getFields().toString();
                            if (!all.toLowerCase().contains(kw.toLowerCase())) continue;
                        }
                        Map<String, Object> row = new LinkedHashMap<>();
                        String id = e.getID() == null ? "" : e.getID().toString();
                        lastId = id;
                        row.put("id", id);
                        List<Map<String, String>> fields = new ArrayList<>();
                        if (e.getFields() != null) {
                            for (Map.Entry<String, String> f : e.getFields().entrySet()) {
                                Map<String, String> fv = new LinkedHashMap<>();
                                fv.put("field", f.getKey());
                                fv.put("value", f.getValue());
                                fields.add(fv);
                            }
                        }
                        row.put("fields", fields);
                        rows.add(row);
                    }
                    out.put("size", size);
                    out.put("rows", rows);
                    out.put("cursor", lastId);
                    out.put("finished", rows.size() < safeLimit || "0".equals(cur));
                }
                default -> {
                    Map<String, Object> d = detail(connId, key, db);
                    out.put("rows", d.get("value"));
                    out.put("size", d.get("size"));
                    out.put("finished", true);
                    out.put("cursor", "0");
                }
            }
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("分段读取集合失败: " + redisErr(e));
        }
    }

    public Map<String, Object> keyMemory(String connId, String key, Integer db) {
        ConnectionConfig c = redisConn(connId);
        try (UnifiedJedis j = open(c, db)) {
            String type = normalizeType(j.type(key));
            long ttl = j.ttl(key);
            long bytes = -1;
            try {
                Object raw = j.sendCommand(() -> SafeEncoder.encode("MEMORY"), "USAGE", key);
                if (raw instanceof Number n) bytes = n.longValue();
                else if (raw != null) bytes = Long.parseLong(String.valueOf(raw).trim());
            } catch (Exception ignore) { /* fallback below */ }
            if (bytes < 0) {
                try {
                    switch (type) {
                        case "string" -> bytes = j.strlen(key);
                        case "hash" -> bytes = j.hlen(key);
                        case "list" -> bytes = j.llen(key);
                        case "set" -> bytes = j.scard(key);
                        case "zset" -> bytes = j.zcard(key);
                        case "stream" -> bytes = j.xlen(key);
                        default -> bytes = -1;
                    }
                } catch (Exception ignore) { bytes = -1; }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("key", key);
            out.put("type", type);
            out.put("ttl", ttl);
            out.put("bytes", bytes);
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("读取 Key 内存占用失败: " + redisErr(e));
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> exportKeys(String connId, Integer db, List<String> keys) {
        List<Map<String, Object>> items = new ArrayList<>();
        int missing = 0;
        for (String k : keys == null ? List.<String>of() : keys) {
            if (k == null || k.isBlank()) continue;
            try {
                Map<String, Object> d = detail(connId, k, db);
                if (!Boolean.TRUE.equals(d.get("exists"))) { missing++; continue; }
                items.add(d);
            } catch (Exception e) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("key", k);
                err.put("error", redisErr(e));
                items.add(err);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("count", items.size());
        out.put("missing", missing);
        out.put("db", db == null ? 0 : db);
        out.put("exportedAt", System.currentTimeMillis());
        out.put("items", items);
        return out;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> importKeys(String connId, Integer db, List<Map<String, Object>> items, boolean overwrite) {
        ConnectionConfig c = redisConn(connId);
        int imported = 0;
        int skipped = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        try (UnifiedJedis j = open(c, db)) {
            for (Map<String, Object> it : items == null ? List.<Map<String, Object>>of() : items) {
                if (it == null) continue;
                String key = it.get("key") == null ? "" : String.valueOf(it.get("key")).trim();
                if (key.isEmpty()) continue;
                String type = normalizeType(it.get("type") == null ? "string" : String.valueOf(it.get("type")));
                try {
                    if (j.exists(key)) {
                        if (!overwrite) { skipped++; continue; }
                        j.del(key);
                    }
                    Object val = it.get("value");
                    switch (type) {
                        case "string" -> j.set(key, val == null ? "" : String.valueOf(val));
                        case "hash" -> {
                            if (val instanceof List<?> list) {
                                for (Object o : list) {
                                    if (o instanceof Map<?, ?> m) {
                                        Map<String, Object> mm = stringKeyMap(m);
                                        j.hset(key, str(mm.get("field")), str(mm.get("value")));
                                    }
                                }
                            }
                        }
                        case "list" -> {
                            if (val instanceof List<?> list) {
                                for (Object o : list) if (o != null) j.rpush(key, String.valueOf(o));
                            }
                        }
                        case "set" -> {
                            if (val instanceof List<?> list) {
                                List<String> members = new ArrayList<>();
                                for (Object o : list) if (o != null) members.add(String.valueOf(o));
                                if (!members.isEmpty()) j.sadd(key, members.toArray(new String[0]));
                            }
                        }
                        case "zset" -> {
                            if (val instanceof List<?> list) {
                                for (Object o : list) {
                                    if (o instanceof Map<?, ?> m) {
                                        Map<String, Object> mm = stringKeyMap(m);
                                        String member = str(mm.get("member"));
                                        double score = 0;
                                        try { score = Double.parseDouble(str(mm.get("score"))); } catch (Exception ignore) { score = 0; }
                                        if (!member.isEmpty()) j.zadd(key, score, member);
                                    }
                                }
                            }
                        }
                        case "stream" -> {
                            if (val instanceof List<?> list) {
                                for (Object o : list) {
                                    if (o instanceof Map<?, ?> m) {
                                        Map<String, Object> mm = stringKeyMap(m);
                                        Object fs = mm.get("fields");
                                        Map<String, String> fmap = new LinkedHashMap<>();
                                        if (fs instanceof List<?> fl) {
                                            for (Object fo : fl) {
                                                if (fo instanceof Map<?, ?> fm) {
                                                    Map<String, Object> fmm = stringKeyMap(fm);
                                                    fmap.put(str(fmm.get("field")), str(fmm.get("value")));
                                                }
                                            }
                                        }
                                        if (!fmap.isEmpty()) j.xadd(key, StreamEntryID.NEW_ENTRY, fmap);
                                    }
                                }
                            }
                        }
                        case "json" -> j.sendCommand(JSON_SET, key, "$", val == null ? "{}" : String.valueOf(val));
                        default -> {
                            // unknown type: treat as string if scalar
                            if (val != null && !(val instanceof List<?>) && !(val instanceof Map<?, ?>)) j.set(key, String.valueOf(val));
                        }
                    }
                    long ttl = 0;
                    try { ttl = Long.parseLong(str(it.get("ttl")).trim()); } catch (Exception ignore) { ttl = 0; }
                    if (ttl > 0) j.expire(key, ttl);
                    imported++;
                } catch (Exception ex) {
                    Map<String, Object> err = new LinkedHashMap<>();
                    err.put("key", key);
                    err.put("error", redisErr(ex));
                    errors.add(err);
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", errors.isEmpty());
            out.put("imported", imported);
            out.put("skipped", skipped);
            out.put("errors", errors);
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("导入 Key 失败: " + redisErr(e));
        }
    }

    // ---------- Pub/Sub ----------
    private static final class PubSubState {
        Jedis jedis;
        JedisPubSub sub;
        volatile boolean running;
        volatile String error = "";
        final List<Map<String, Object>> messages = java.util.Collections.synchronizedList(new ArrayList<>());
        String mode = "";
    }

    private final java.util.concurrent.ConcurrentHashMap<String, PubSubState> pubsubMap = new java.util.concurrent.ConcurrentHashMap<>();

    private Jedis directJedis(ConnectionConfig c) throws Exception {
        Object[] endpoint = sshService.endpoint(c);
        HostAndPort hp = new HostAndPort(String.valueOf(endpoint[0]), (Integer) endpoint[1]);
        Jedis j;
        if (c.proxyUrl != null && !c.proxyUrl.trim().isEmpty()) {
            j = new Jedis(new RedisProxySocketFactory(hp.getHost(), hp.getPort(), c.proxyUrl.trim(), sslOn(c)),
                    baseConfig(c).ssl(false).database(0).build());
        } else {
            j = new Jedis(hp, baseConfig(c).database(0).build());
        }
        j.connect();
        return j;
    }

    private static Map<String, Object> pubSubStatus(PubSubState st, String connId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("connId", connId);
        out.put("running", st != null && st.running);
        out.put("error", st == null ? "" : st.error);
        out.put("mode", st == null ? "" : st.mode);
        out.put("messages", st == null ? new ArrayList<>() : new ArrayList<>(st.messages));
        out.put("count", st == null ? 0 : st.messages.size());
        return out;
    }

    public Map<String, Object> pubsubStart(String connId, List<String> channels, List<String> patterns) {
        ConnectionConfig c = redisConn(connId);
        pubsubStop(connId);
        List<String> chs = new ArrayList<>();
        if (channels != null) for (String s : channels) if (s != null && !s.trim().isEmpty()) chs.add(s.trim());
        List<String> pats = new ArrayList<>();
        if (patterns != null) for (String s : patterns) if (s != null && !s.trim().isEmpty()) pats.add(s.trim());
        if (chs.isEmpty() && pats.isEmpty()) throw new ApiException("请填写订阅频道或频道模式");
        try {
            Jedis j = directJedis(c);
            PubSubState st = new PubSubState();
            st.jedis = j;
            st.running = true;
            st.mode = !pats.isEmpty() ? "pattern" : "channel";
            st.sub = new JedisPubSub() {
                private void add(String type, String channel, String message, String pattern) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("at", System.currentTimeMillis());
                    m.put("type", type);
                    m.put("channel", channel);
                    m.put("pattern", pattern == null ? "" : pattern);
                    m.put("message", message == null ? "" : message);
                    synchronized (st.messages) {
                        st.messages.add(m);
                        while (st.messages.size() > 500) st.messages.remove(0);
                    }
                }
                @Override public void onMessage(String channel, String message) { add("message", channel, message, ""); }
                @Override public void onPMessage(String pattern, String channel, String message) { add("pmessage", channel, message, pattern); }
                @Override public void onSubscribe(String channel, int subscribedChannels) { add("subscribe", channel, "subscribed=" + subscribedChannels, ""); }
                @Override public void onUnsubscribe(String channel, int subscribedChannels) { add("unsubscribe", channel, "subscribed=" + subscribedChannels, ""); }
                @Override public void onPSubscribe(String pattern, int subscribedChannels) { add("psubscribe", pattern, "subscribed=" + subscribedChannels, ""); }
                @Override public void onPUnsubscribe(String pattern, int subscribedChannels) { add("punsubscribe", pattern, "subscribed=" + subscribedChannels, ""); }
            };
            pubsubMap.put(connId, st);
            Thread th = new Thread(() -> {
                try {
                    if (!pats.isEmpty()) j.psubscribe(st.sub, pats.toArray(new String[0]));
                    else j.subscribe(st.sub, chs.toArray(new String[0]));
                } catch (Exception e) {
                    st.error = redisErr(e);
                } finally {
                    st.running = false;
                    try { j.close(); } catch (Exception ignore) { /* ignore */ }
                }
            }, "opstool-redis-pubsub-" + connId);
            th.setDaemon(true);
            th.start();
            return pubSubStatus(st, connId);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("启动订阅失败: " + redisErr(e));
        }
    }

    public Map<String, Object> pubsubStatus(String connId) {
        return pubSubStatus(pubsubMap.get(connId), connId);
    }

    public Map<String, Object> pubsubStop(String connId) {
        PubSubState st = pubsubMap.remove(connId);
        if (st != null) {
            st.running = false;
            try { st.sub.unsubscribe(); } catch (Exception ignore) { /* ignore */ }
            try { st.sub.punsubscribe(); } catch (Exception ignore) { /* ignore */ }
            try { st.jedis.close(); } catch (Exception ignore) { /* ignore */ }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("running", false);
        return out;
    }

    public Map<String, Object> pubsubPublish(String connId, Integer db, String channel, String message) {
        ConnectionConfig c = redisConn(connId);
        if (channel == null || channel.isBlank()) throw new ApiException("请填写频道名称");
        try (UnifiedJedis j = open(c, db)) {
            long receivers = j.publish(channel.trim(), message == null ? "" : message);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("receivers", receivers);
            return out;
        } catch (Exception e) {
            throw new ApiException("发布消息失败: " + redisErr(e));
        }
    }

    // ---------- MONITOR ----------
    private static final class MonitorState {
        Jedis jedis;
        volatile boolean running;
        volatile String error = "";
        volatile long seq = 0;
        final List<Map<String, Object>> lines = java.util.Collections.synchronizedList(new ArrayList<>());
    }

    private final java.util.concurrent.ConcurrentHashMap<String, MonitorState> monitorMap = new java.util.concurrent.ConcurrentHashMap<>();

    public Map<String, Object> monitorStart(String connId) {
        ConnectionConfig c = redisConn(connId);
        monitorStop(connId);
        try {
            Jedis j = directJedis(c);
            MonitorState st = new MonitorState();
            st.jedis = j;
            st.running = true;
            monitorMap.put(connId, st);
            Thread th = new Thread(() -> {
                try {
                    j.monitor(new JedisMonitor() {
                        @Override public void onCommand(String command) {
                            Map<String, Object> row = new LinkedHashMap<>();
                            row.put("seq", ++st.seq);
                            row.put("at", System.currentTimeMillis());
                            row.put("command", command);
                            synchronized (st.lines) {
                                st.lines.add(row);
                                while (st.lines.size() > 1000) st.lines.remove(0);
                            }
                        }
                    });
                } catch (Exception e) {
                    st.error = redisErr(e);
                } finally {
                    st.running = false;
                    try { j.close(); } catch (Exception ignore) { /* ignore */ }
                }
            }, "opstool-redis-monitor-" + connId);
            th.setDaemon(true);
            th.start();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("running", true);
            out.put("error", "");
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("启动 MONITOR 失败: " + redisErr(e));
        }
    }

    public Map<String, Object> monitorPoll(String connId, long since) {
        MonitorState st = monitorMap.get(connId);
        List<Map<String, Object>> outLines = new ArrayList<>();
        long maxSeq = since;
        if (st != null) {
            synchronized (st.lines) {
                for (Map<String, Object> row : st.lines) {
                    long seq = row.get("seq") instanceof Number n ? n.longValue() : 0;
                    if (seq > since) outLines.add(new LinkedHashMap<>(row));
                    if (seq > maxSeq) maxSeq = seq;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("running", st != null && st.running);
        out.put("error", st == null ? "" : st.error);
        out.put("lines", outLines);
        out.put("seq", maxSeq);
        return out;
    }

    public Map<String, Object> monitorStop(String connId) {
        MonitorState st = monitorMap.remove(connId);
        if (st != null) {
            st.running = false;
            try { st.jedis.close(); } catch (Exception ignore) { /* ignore */ }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("running", false);
        return out;
    }

    private static Map<String, Object> stringKeyMap(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
        return out;
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

}
