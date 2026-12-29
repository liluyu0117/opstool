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

    private DefaultJedisClientConfig.Builder baseConfig(ConnectionConfig c) {
        DefaultJedisClientConfig.Builder b = DefaultJedisClientConfig.builder()
                .connectionTimeoutMillis(5000)
                .socketTimeoutMillis(10000);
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

    private UnifiedJedis open(ConnectionConfig c, Integer dbOverride) throws Exception {
        List<HostAndPort> seeds = seedsOf(c);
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
        ConnectionConfig c = redisConn(connId);
        String pat = (pattern == null || pattern.isEmpty()) ? "*" : pattern;
        String cur = (cursor == null || cursor.isEmpty()) ? "0" : cursor;
        int target = Math.max(1, Math.min(limit, 2000));
        if (isCluster(c)) {
            return clusterScan(c, pat, cur, target);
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
            out.put("keys", items);
            out.put("cursor", next);
            out.put("finished", "0".equals(next));
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("SCAN 失败: " + redisErr(e));
        }
    }

    /**
     * Scan every master of a Redis Cluster. The opaque cursor is "<masterIndex>:<nodeCursor>".
     */
    private Map<String, Object> clusterScan(ConnectionConfig c, String pat, String cur, int target) {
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
        out.put("keys", items);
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
}
