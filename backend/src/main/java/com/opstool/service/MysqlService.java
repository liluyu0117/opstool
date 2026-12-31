package com.opstool.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opstool.model.ConnectionConfig;
import com.opstool.store.ConnectionStore;
import com.opstool.store.SqlAuditStore;
import com.opstool.util.ApiException;
import com.opstool.util.Errs;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class MysqlService {

    private static final int MAX_ROWS = 500;

    private final ConnectionStore store;
    private final SshService sshService;
    private final SqlAuditStore auditStore;

    public MysqlService(ConnectionStore store, SshService sshService, SqlAuditStore auditStore) {
        this.store = store;
        this.sshService = sshService;
        this.auditStore = auditStore;
    }

    // ---------- SQL audit ----------
    private void audit(String source, ConnectionConfig c, String database, String sql, long start,
                       boolean success, long rows, long affected, String error) {
        try {
            Map<String, Object> rec = new LinkedHashMap<>();
            rec.put("connId", c == null ? "" : c.id);
            rec.put("connName", c == null ? "" : c.name);
            rec.put("connType", c == null ? "" : c.type);
            rec.put("host", c == null ? "" : c.host + ":" + c.port);
            rec.put("database", database == null ? "" : database);
            rec.put("source", source == null ? "" : source);
            rec.put("sql", sql == null ? "" : sql);
            rec.put("elapsedMs", start > 0 ? Math.max(0, System.currentTimeMillis() - start) : 0);
            rec.put("success", success);
            rec.put("rows", rows);
            rec.put("affected", affected);
            rec.put("error", error == null ? "" : error);
            auditStore.record(rec);
        } catch (Exception ignore) {
            // audit must never break SQL execution
        }
    }

    private static String auditErr(Throwable e) {
        String m = Errs.message(e);
        return m == null ? "" : m;
    }

    /** Render a prepared SQL (with ? placeholders) into a readable statement for the audit log. */
    private static String renderSql(String sql, List<?> params) {
        if (sql == null) return "";
        if (params == null || params.isEmpty() || !sql.contains("?")) return sql;
        StringBuilder sb = new StringBuilder();
        int pi = 0;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (ch == '?' && pi < params.size()) {
                Object v = params.get(pi++);
                if (v == null) {
                    sb.append("NULL");
                } else if (v instanceof Number) {
                    sb.append(v);
                } else {
                    sb.append('\'').append(String.valueOf(v).replace("\\", "\\\\").replace("'", "\\'")
                            .replace("\n", "\\n").replace("\r", "\\r")).append('\'');
                }
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private ConnectionConfig mysqlConn(String connId) {
        ConnectionConfig c = store.get(connId);
        if (c == null) {
            throw new ApiException("连接不存在");
        }
        if (!"MYSQL".equals(c.type)) {
            throw new ApiException("不是 MySQL 连接");
        }
        return c;
    }

    private Connection open(ConnectionConfig c, String database) throws Exception {
        return open(c, database, false);
    }

    // ---------- lightweight per-(connection, database) JDBC connection pool ----------
    // Every API call used to open a brand-new MySQL connection (TLS/auth handshake on each request),
    // which dominates latency against remote databases. open() now hands out a proxy whose close()
    // returns the physical connection to the pool, so all existing try-with-resources call sites
    // keep working unchanged.
    private static final int POOL_MAX_PER_KEY = 4;
    private static final long POOL_IDLE_MS = 90_000L;
    private static final long POOL_VALIDATE_AFTER_MS = 20_000L;

    private static final class PooledConn {
        final Connection conn;
        long lastUsed;

        PooledConn(Connection conn) {
            this.conn = conn;
            this.lastUsed = System.currentTimeMillis();
        }
    }

    private final Map<String, Deque<PooledConn>> connPool = new ConcurrentHashMap<>();

    // Short-lived metadata cache so table data / structure requests do not re-query information_schema
    // on every page/filter refresh. Invalidated automatically on DDL changes.
    private static final long TABLE_INFO_TTL_MS = 20_000L;
    private static final long TABLE_META_TTL_MS = 20_000L;

    private static final class TableInfo {
        final List<String> cols;
        final List<String> pks;
        final Map<String, String> comments;
        final boolean baseTable;
        final long approxRows;
        final long at;

        TableInfo(List<String> cols, List<String> pks, Map<String, String> comments, boolean baseTable, long approxRows, long at) {
            this.cols = cols;
            this.pks = pks;
            this.comments = comments;
            this.baseTable = baseTable;
            this.approxRows = approxRows;
            this.at = at;
        }
    }

    private static final class TableMetaEntry {
        final Map<String, Object> value;
        final long at;

        TableMetaEntry(Map<String, Object> value, long at) {
            this.value = value;
            this.at = at;
        }
    }

    private final Map<String, TableInfo> tableInfoCache = new ConcurrentHashMap<>();
    private final Map<String, TableMetaEntry> tableMetaCache = new ConcurrentHashMap<>();

    private void clearTableInfoCache(String connId) {
        if (connId == null || connId.isEmpty()) {
            return;
        }
        String prefix = connId + "|";
        tableInfoCache.keySet().removeIf(k -> k.startsWith(prefix));
        tableMetaCache.keySet().removeIf(k -> k.startsWith(prefix));
    }
    private final ScheduledExecutorService poolCleaner = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "mysql-pool-cleaner");
        t.setDaemon(true);
        return t;
    });

    @PostConstruct
    private void startPoolCleaner() {
        poolCleaner.scheduleWithFixedDelay(this::cleanIdleConnections, 30, 30, TimeUnit.SECONDS);
    }

    @PreDestroy
    private void shutdownPool() {
        poolCleaner.shutdownNow();
        for (String key : new ArrayList<>(connPool.keySet())) {
            Deque<PooledConn> dq = connPool.remove(key);
            if (dq == null) {
                continue;
            }
            synchronized (dq) {
                for (PooledConn pc : dq) {
                    closeQuietly(pc.conn);
                }
                dq.clear();
            }
        }
    }

    private void cleanIdleConnections() {
        long now = System.currentTimeMillis();
        for (String key : new ArrayList<>(connPool.keySet())) {
            Deque<PooledConn> dq = connPool.get(key);
            if (dq == null) {
                continue;
            }
            List<Connection> stale = new ArrayList<>();
            synchronized (dq) {
                Iterator<PooledConn> it = dq.iterator();
                while (it.hasNext()) {
                    PooledConn pc = it.next();
                    if (now - pc.lastUsed > POOL_IDLE_MS) {
                        stale.add(pc.conn);
                        it.remove();
                    }
                }
            }
            for (Connection staleConn : stale) {
                closeQuietly(staleConn);
            }
        }
    }

    private static void closeQuietly(Connection conn) {
        if (conn == null) {
            return;
        }
        try {
            conn.close();
        } catch (Exception ignored) {
            // ignore
        }
    }

    /** The catalog is a local flag on Connector/J, so this check costs no round trip. */
    private static boolean isSameCatalog(Connection conn, String db) {
        try {
            String cur = conn.getCatalog();
            if (db.isEmpty()) {
                return cur == null || cur.isEmpty();
            }
            return db.equalsIgnoreCase(cur == null ? "" : cur);
        } catch (Exception e) {
            return false;
        }
    }

    private Connection open(ConnectionConfig c, String database, boolean multiQueries) throws Exception {
        String db = database == null ? "" : database.trim();
        String key = c.id + "|" + db + (multiQueries ? "|multi" : "");
        Deque<PooledConn> dq = connPool.computeIfAbsent(key, k -> new ArrayDeque<>());
        long now = System.currentTimeMillis();
        while (true) {
            PooledConn pc;
            synchronized (dq) {
                pc = dq.pollFirst();
            }
            if (pc == null) {
                break;
            }
            Connection raw = pc.conn;
            try {
                if (now - pc.lastUsed > POOL_IDLE_MS || raw.isClosed() || !isSameCatalog(raw, db)) {
                    closeQuietly(raw);
                    continue;
                }
                // quick liveness check only when the connection has been idle for a while
                if (now - pc.lastUsed > POOL_VALIDATE_AFTER_MS && !raw.isValid(2)) {
                    closeQuietly(raw);
                    continue;
                }
                return wrapPooled(key, raw);
            } catch (Exception e) {
                closeQuietly(raw);
            }
        }
        Object[] endpoint = sshService.endpoint(c);
        String host = String.valueOf(endpoint[0]);
        int port = (Integer) endpoint[1];
        String url = "jdbc:mysql://" + host + ":" + port + "/"
                + URLEncoder.encode(db, StandardCharsets.UTF_8)
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
                + "&characterEncoding=UTF-8&connectTimeout=8000&socketTimeout=60000"
                + (multiQueries ? "&allowMultiQueries=true" : "");
        Connection raw = DriverManager.getConnection(url, c.username == null ? "" : c.username, store.password(c));
        return wrapPooled(key, raw);
    }

    private Connection wrapPooled(String key, Connection raw) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
            if ("close".equals(method.getName()) && (args == null || args.length == 0)) {
                returnToPool(key, raw);
                return null;
            }
            try {
                return method.invoke(raw, args);
            } catch (InvocationTargetException e) {
                throw e.getTargetException();
            }
        });
    }

    private void returnToPool(String key, Connection raw) {
        boolean healthy;
        try {
            healthy = raw != null && !raw.isClosed() && raw.getAutoCommit();
        } catch (Exception e) {
            healthy = false;
        }
        if (healthy) {
            Deque<PooledConn> dq = connPool.computeIfAbsent(key, k -> new ArrayDeque<>());
            synchronized (dq) {
                if (dq.size() < POOL_MAX_PER_KEY) {
                    dq.addFirst(new PooledConn(raw));
                    return;
                }
            }
        }
        closeQuietly(raw);
    }

    /** Close pooled connections of a deleted/edited connection config (best-effort). */
    public void evictConnection(String connId) {
        if (connId == null || connId.isEmpty()) {
            return;
        }
        for (String key : new ArrayList<>(connPool.keySet())) {
            if (!key.startsWith(connId + "|")) {
                continue;
            }
            Deque<PooledConn> dq = connPool.remove(key);
            if (dq == null) {
                continue;
            }
            synchronized (dq) {
                for (PooledConn pc : dq) {
                    closeQuietly(pc.conn);
                }
                dq.clear();
            }
        }
    }

    public Map<String, Object> test(String connId) {
        ConnectionConfig c = mysqlConn(connId);
        try (Connection conn = open(c, "");
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT VERSION()")) {
            rs.next();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("message", "MySQL " + rs.getString(1));
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("MySQL 连接失败", e);
        }
    }

    public List<Map<String, Object>> listDatabases(String connId) {
        ConnectionConfig c = mysqlConn(connId);
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection conn = open(c, "");
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SHOW DATABASES")) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", rs.getString(1));
                out.add(m);
            }
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("获取数据库列表失败", e);
        }
    }

    public List<Map<String, Object>> listTables(String connId, String database) {
        ConnectionConfig c = mysqlConn(connId);
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection conn = open(c, "");
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT table_name, table_type, table_rows, table_comment " +
                             "FROM information_schema.tables WHERE table_schema = ? ORDER BY table_name")) {
            ps.setString(1, database);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", rs.getString(1));
                    m.put("type", rs.getString(2));
                    m.put("rows", rs.getLong(3));
                    m.put("comment", rs.getString(4));
                    out.add(m);
                }
            }
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("获取表列表失败", e);
        }
    }

    public Map<String, Object> execute(String connId, String database, String rawSql) {
        return execute(connId, database, rawSql, "查询");
    }

    /**
     * 把 SQL 文本按顶层分号拆成多条语句；忽略单引号、双引号、反引号以及注释里的分号。
     */
    public static List<String> splitSqlStatements(String sql) {
        List<String> out = new ArrayList<>();
        if (sql == null) {
            return out;
        }
        StringBuilder cur = new StringBuilder();
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char ch = sql.charAt(i);
            char next = i + 1 < n ? sql.charAt(i + 1) : '\0';
            if (ch == '\'' || ch == '"' || ch == '`') {
                char q = ch;
                cur.append(ch);
                i++;
                while (i < n) {
                    char c2 = sql.charAt(i);
                    cur.append(c2);
                    if (c2 == '\\' && q != '`' && i + 1 < n) {
                        i++;
                        cur.append(sql.charAt(i));
                    } else if (c2 == q) {
                        if (q != '`' && i + 1 < n && sql.charAt(i + 1) == q) {
                            i++;
                            cur.append(sql.charAt(i));
                        } else {
                            i++;
                            break;
                        }
                    }
                    i++;
                }
                continue;
            }
            if (ch == '-' && next == '-' && (i + 2 >= n || Character.isWhitespace(sql.charAt(i + 2)))) {
                int j = sql.indexOf('\n', i);
                if (j < 0) {
                    j = n;
                }
                cur.append(sql, i, j);
                i = j;
                continue;
            }
            if (ch == '#') {
                int j = sql.indexOf('\n', i);
                if (j < 0) {
                    j = n;
                }
                cur.append(sql, i, j);
                i = j;
                continue;
            }
            if (ch == '/' && next == '*') {
                int j = sql.indexOf("*/", i + 2);
                j = j < 0 ? n : j + 2;
                cur.append(sql, i, j);
                i = j;
                continue;
            }
            if (ch == ';') {
                String stmt = cur.toString().trim();
                if (hasSqlContent(stmt)) {
                    out.add(stmt);
                }
                cur.setLength(0);
                i++;
                continue;
            }
            cur.append(ch);
            i++;
        }
        String tail = cur.toString().trim();
        if (hasSqlContent(tail)) {
            out.add(tail);
        }
        return out;
    }

    /** 去掉注释后是否还有实际 SQL 内容。 */
    private static boolean hasSqlContent(String stmt) {
        if (stmt == null) {
            return false;
        }
        String s = stmt.replaceAll("(?s)/\\*.*?\\*/", " ");
        s = s.replaceAll("(?m)--[^\\n]*$", " ").replaceAll("(?m)^\\s*#[^\\n]*$", " ");
        return !s.trim().isEmpty();
    }

    public Map<String, Object> execute(String connId, String database, String rawSql, String source) {
        ConnectionConfig c = mysqlConn(connId);
        if (rawSql == null || rawSql.trim().isEmpty()) {
            throw new ApiException("SQL 不能为空");
        }
        String sql = rawSql.trim();
        List<String> statements = splitSqlStatements(sql);
        if (statements.isEmpty()) {
            throw new ApiException("SQL 不能为空");
        }
        long start = System.currentTimeMillis();
        try (Connection conn = open(c, database);
             Statement st = conn.createStatement()) {
            st.setQueryTimeout(30);
            st.setMaxRows(MAX_ROWS + 1);
            Map<String, Object> out = new LinkedHashMap<>();
            long rowCount = 0;
            long affectedSum = 0;
            // 逐条执行（同一连接、同一会话，保证 SET @变量 对后续 SELECT 生效），返回最后一条语句的结果
            for (int si = 0; si < statements.size(); si++) {
                String stmt = statements.get(si);
                boolean hasResult = st.execute(stmt);
                out = new LinkedHashMap<>();
                long rowCountThis = 0;
                if (hasResult) {
                    try (ResultSet rs = st.getResultSet()) {
                        ResultSetMetaData md = rs.getMetaData();
                        int count = md.getColumnCount();
                        List<Map<String, Object>> columns = new ArrayList<>();
                        for (int i = 1; i <= count; i++) {
                            Map<String, Object> col = new LinkedHashMap<>();
                            col.put("label", md.getColumnLabel(i));
                            col.put("type", md.getColumnTypeName(i));
                            columns.add(col);
                        }
                        List<List<String>> rows = new ArrayList<>();
                        boolean truncated = false;
                        while (rs.next()) {
                            if (rows.size() >= MAX_ROWS) {
                                truncated = true;
                                break;
                            }
                            List<String> row = new ArrayList<>(count);
                            for (int i = 1; i <= count; i++) {
                                row.add(rs.getString(i));
                            }
                            rows.add(row);
                        }
                        rowCountThis = rows.size();
                        out.put("kind", "rows");
                        out.put("columns", columns);
                        out.put("rows", rows);
                        out.put("truncated", truncated);
                    }
                } else {
                    long affectedThis = Math.max(0, st.getUpdateCount());
                    out.put("kind", "update");
                    out.put("updateCount", st.getUpdateCount());
                    affectedSum += affectedThis;
                }
                rowCount = rowCountThis;
                if (statements.size() > 1) {
                    out.put("statementIndex", si + 1);
                }
            }
            if (statements.size() > 1) {
                out.put("statementCount", statements.size());
                out.put("affectedTotal", affectedSum);
            }
            out.put("elapsedMs", System.currentTimeMillis() - start);
            audit(source, c, database, sql, start, true, rowCount, affectedSum, "");
            return out;
        } catch (ApiException e) {
            audit(source, c, database, sql, start, false, 0, 0, e.getMessage());
            throw e;
        } catch (Exception e) {
            audit(source, c, database, sql, start, false, 0, 0, auditErr(e));
            throw dbFail(null, e);
        }
    }

    public Map<String, Object> objects(String connId, String database) {
        ConnectionConfig c = mysqlConn(connId);
        List<Map<String, Object>> tables = new ArrayList<>();
        List<Map<String, Object>> views = new ArrayList<>();
        Map<String, Object> counts = new LinkedHashMap<>();
        long procedures = 0;
        long functions = 0;
        long triggers = 0;
        long events = 0;
        try (Connection conn = open(c, "")) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT table_name, table_type, table_rows, table_comment " +
                            "FROM information_schema.tables WHERE table_schema = ? ORDER BY table_name")) {
                ps.setString(1, database);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("name", rs.getString(1));
                        m.put("rows", rs.getLong(3));
                        m.put("comment", rs.getString(4) == null ? "" : rs.getString(4));
                        if ("VIEW".equalsIgnoreCase(rs.getString(2))) {
                            views.add(m);
                        } else {
                            tables.add(m);
                        }
                    }
                }
            }
        } catch (Exception e) {
            throw dbFail("获取数据库对象失败", e);
        }
        counts.put("tables", tables.size());
        counts.put("views", views.size());
        // routines / triggers / events counts are fetched separately via objectCounts() so the
        // table list itself returns without waiting for the slower information_schema queries
        counts.put("procedures", procedures);
        counts.put("functions", functions);
        counts.put("triggers", triggers);
        counts.put("events", events);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tables", tables);
        out.put("views", views);
        out.put("counts", counts);
        return out;
    }

    /** Counts of procedures / functions / triggers / events in one round trip (slow on remote servers, fetched lazily). */
    public Map<String, Object> objectCounts(String connId, String database) {
        ConnectionConfig c = mysqlConn(connId);
        long procedures = 0;
        long functions = 0;
        long triggers = 0;
        long events = 0;
        try (Connection conn = open(c, "");
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT 'PROCEDURE' AS k, COUNT(*) AS v FROM information_schema.routines WHERE routine_schema = ? AND routine_type = 'PROCEDURE' " +
                             "UNION ALL SELECT 'FUNCTION', COUNT(*) FROM information_schema.routines WHERE routine_schema = ? AND routine_type = 'FUNCTION' " +
                             "UNION ALL SELECT 'TRIGGER', COUNT(*) FROM information_schema.triggers WHERE trigger_schema = ? " +
                             "UNION ALL SELECT 'EVENT', COUNT(*) FROM information_schema.events WHERE event_schema = ?")) {
            for (int i = 1; i <= 4; i++) {
                ps.setString(i, database);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String k = rs.getString(1);
                    long v = rs.getLong(2);
                    if ("PROCEDURE".equalsIgnoreCase(k)) {
                        procedures = v;
                    } else if ("FUNCTION".equalsIgnoreCase(k)) {
                        functions = v;
                    } else if ("TRIGGER".equalsIgnoreCase(k)) {
                        triggers = v;
                    } else if ("EVENT".equalsIgnoreCase(k)) {
                        events = v;
                    }
                }
            }
        } catch (Exception e) {
            // e.g. missing privileges: keep zero counts
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("procedures", procedures);
        out.put("functions", functions);
        out.put("triggers", triggers);
        out.put("events", events);
        return out;
    }

    public Map<String, Object> tableMeta(String connId, String database, String table) {
        ConnectionConfig c = mysqlConn(connId);
        String dbName = database == null ? "" : database.trim();
        String tbl = table == null ? "" : table.trim();
        if (dbName.isEmpty() || tbl.isEmpty()) {
            throw new ApiException("数据库名和表名不能为空");
        }
        List<Map<String, Object>> columns = new ArrayList<>();
        List<Map<String, Object>> indexes = new ArrayList<>();
        String ddl = "";
        String quoted = quoteId(dbName) + "." + quoteId(tbl);
        String metaKey = c.id + "|" + dbName + "|" + tbl;
        long now = System.currentTimeMillis();
        TableMetaEntry cached = tableMetaCache.get(metaKey);
        if (cached != null && now - cached.at < TABLE_META_TTL_MS) {
            return new LinkedHashMap<>(cached.value);
        }
        try (Connection conn = open(c, dbName)) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT column_name, column_type, is_nullable, column_default, column_key, column_comment, extra " +
                            "FROM information_schema.columns WHERE table_schema = ? AND table_name = ? ORDER BY ordinal_position")) {
                ps.setString(1, dbName);
                ps.setString(2, tbl);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("name", rs.getString(1));
                        m.put("type", rs.getString(2));
                        m.put("nullable", rs.getString(3));
                        m.put("defaultValue", rs.getString(4));
                        m.put("key", rs.getString(5));
                        m.put("comment", rs.getString(6));
                        m.put("extra", rs.getString(7));
                        columns.add(m);
                    }
                }
            }
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SHOW INDEX FROM " + quoted)) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", rs.getString("Key_name"));
                    m.put("column", rs.getString("Column_name"));
                    m.put("unique", rs.getInt("Non_unique") == 0);
                    m.put("seq", rs.getInt("Seq_in_index"));
                    indexes.add(m);
                }
            }
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SHOW CREATE TABLE " + quoted)) {
                if (rs.next()) {
                    ddl = rs.getString(2);
                }
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("获取表信息失败", e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("columns", columns);
        out.put("indexes", indexes);
        out.put("ddl", ddl);
        tableMetaCache.put(metaKey, new TableMetaEntry(new LinkedHashMap<>(out), System.currentTimeMillis()));
        return out;
    }

    private static ApiException dbFail(String action, Throwable e) {
        String raw = Errs.message(e);
        String hint = Errs.networkHint(e);
        if (hint != null) {
            return new ApiException((action == null ? "" : action + "失败：") + hint, raw);
        }
        if (action == null) {
            return new ApiException(raw, raw);
        }
        return new ApiException(action + "失败：" + raw, raw);
    }

    private static String quoteId(String s) {
        return "`" + s.replace("`", "``") + "`";
    }

    private TableInfo tableInfo(Connection conn, ConnectionConfig c, String database, String table) throws Exception {
        String key = c.id + "|" + database + "|" + table;
        long now = System.currentTimeMillis();
        TableInfo hit = tableInfoCache.get(key);
        if (hit != null && now - hit.at < TABLE_INFO_TTL_MS) {
            return hit;
        }
        List<String> cols = new ArrayList<>();
        List<String> pks = new ArrayList<>();
        Map<String, String> comments = new LinkedHashMap<>();
        boolean baseTable = true;
        long approxRows = 0;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT c.column_name, c.column_key, c.column_comment, t.table_type, t.table_rows " +
                        "FROM information_schema.columns c " +
                        "JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name " +
                        "WHERE c.table_schema = ? AND c.table_name = ? ORDER BY c.ordinal_position")) {
            ps.setString(1, database);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                boolean first = true;
                while (rs.next()) {
                    cols.add(rs.getString(1));
                    String cm = rs.getString(3);
                    if (cm != null && !cm.isEmpty()) {
                        comments.put(rs.getString(1), cm);
                    }
                    if ("PRI".equals(rs.getString(2))) {
                        pks.add(rs.getString(1));
                    }
                    if (first) {
                        first = false;
                        baseTable = "BASE TABLE".equalsIgnoreCase(rs.getString(4));
                        approxRows = Math.max(0, rs.getLong(5));
                    }
                }
            }
        }
        TableInfo info = new TableInfo(cols, pks, comments, baseTable, approxRows, now);
        if (!cols.isEmpty()) {
            tableInfoCache.put(key, info);
        }
        return info;
    }

    /** Exact row count used asynchronously by the grid so opening a table never waits for COUNT(*) on large tables. */
    public Map<String, Object> tableCount(String connId, String database, String table, String filter, String filtersJson) {
        ConnectionConfig c = mysqlConn(connId);
        if (database == null || database.isBlank() || table == null || table.isBlank()) {
            throw new ApiException("数据库名和表名不能为空");
        }
        try (Connection conn = open(c, database)) {
            TableInfo info = tableInfo(conn, c, database, table);
            if (info.cols.isEmpty()) {
                throw new ApiException("表不存在: " + table);
            }
            String structuredWhere = buildFilterWhere(filtersJson, info.cols);
            String where = !structuredWhere.isEmpty()
                    ? " WHERE " + structuredWhere
                    : ((filter == null || filter.isBlank()) ? "" : " WHERE " + filter.trim());
            long total = 0;
            try (Statement st = conn.createStatement()) {
                st.setQueryTimeout(30);
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + quoteId(database) + "." + quoteId(table) + where)) {
                    if (rs.next()) {
                        total = rs.getLong(1);
                    }
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("total", total);
            out.put("totalExact", true);
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("统计表行数失败", e);
        }
    }

    public Map<String, Object> tableData(String connId, String database, String table,
                                         int page, int size, String orderBy, String orderDir, String filter) {
        return tableData(connId, database, table, page, size, orderBy, orderDir, filter, null, null);
    }

    public Map<String, Object> tableData(String connId, String database, String table,
                                         int page, int size, String orderBy, String orderDir, String filter,
                                         String filtersJson, String sortsJson) {
        ConnectionConfig c = mysqlConn(connId);
        if (database == null || database.isBlank() || table == null || table.isBlank()) {
            throw new ApiException("数据库名和表名不能为空");
        }
        int safeSize = Math.max(1, Math.min(size <= 0 ? 100 : size, 500));
        int safePage = Math.max(1, page);
        long start = System.currentTimeMillis();
        String auditSql = "SELECT * FROM " + quoteId(database) + "." + quoteId(table);
        try (Connection conn = open(c, database)) {
            // one round trip: columns / primary key / comments + table type / approx row count (cached briefly)
            TableInfo info = tableInfo(conn, c, database, table);
            List<String> cols = info.cols;
            if (cols.isEmpty()) {
                throw new ApiException("表不存在: " + table);
            }
            String structuredWhere = buildFilterWhere(filtersJson, cols);
            String where = !structuredWhere.isEmpty()
                    ? " WHERE " + structuredWhere
                    : ((filter == null || filter.isBlank()) ? "" : " WHERE " + filter.trim());
            String qtable = quoteId(database) + "." + quoteId(table);
            String order = "";
            String structuredOrder = buildSortOrder(sortsJson, cols);
            if (!structuredOrder.isEmpty()) {
                order = " ORDER BY " + structuredOrder;
            } else if (orderBy != null && !orderBy.isBlank()) {
                if (!cols.contains(orderBy)) {
                    throw new ApiException("排序字段不存在: " + orderBy);
                }
                order = " ORDER BY " + quoteId(orderBy) + ("desc".equalsIgnoreCase(orderDir) ? " DESC" : " ASC");
            }
            int offset = (safePage - 1) * safeSize;
            String sql = "SELECT * FROM " + qtable + where + order + " LIMIT ? OFFSET ?";
            auditSql = renderSql(sql, List.of(safeSize, offset));
            List<Map<String, Object>> columns = new ArrayList<>();
            List<List<String>> rows = new ArrayList<>();
            boolean hasMore = false;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, safeSize + 1);
                ps.setInt(2, offset);
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData md = rs.getMetaData();
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("label", md.getColumnLabel(i));
                        m.put("type", md.getColumnTypeName(i));
                        m.put("comment", info.comments.getOrDefault(md.getColumnLabel(i), ""));
                        columns.add(m);
                    }
                    while (rs.next()) {
                        if (rows.size() >= safeSize) {
                            hasMore = true;
                            break;
                        }
                        List<String> row = new ArrayList<>();
                        for (int i = 1; i <= md.getColumnCount(); i++) {
                            row.add(rs.getString(i));
                        }
                        rows.add(row);
                    }
                }
            }
            long minKnown = (long) offset + rows.size() + (hasMore ? 1 : 0);
            long estimate = Math.max(info.approxRows, minKnown);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("columns", columns);
            out.put("rows", rows);
            out.put("total", estimate);
            out.put("totalApprox", true);
            out.put("totalExact", false);
            out.put("hasMore", hasMore);
            out.put("page", safePage);
            out.put("size", safeSize);
            out.put("primaryKeys", info.pks);
            out.put("hasPrimaryKey", !info.pks.isEmpty());
            out.put("editable", info.baseTable);
            out.put("editableReason", info.baseTable ? "" : "视图等非表对象不支持行内编辑");
            out.put("elapsedMs", System.currentTimeMillis() - start);
            audit("表数据-查询", c, database, auditSql, start, true, rows.size(), 0, "");
            return out;
        } catch (ApiException e) {
            audit("表数据-查询", c, database, auditSql, start, false, 0, 0, e.getMessage());
            throw e;
        } catch (Exception e) {
            audit("表数据-查询", c, database, auditSql, start, false, 0, 0, auditErr(e));
            throw dbFail("读取表数据失败", e);
        }
    }

    private static boolean isBaseTable(Connection conn, String database, String table) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT table_type FROM information_schema.tables WHERE table_schema = ? AND table_name = ?")) {
            ps.setString(1, database);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return "BASE TABLE".equalsIgnoreCase(rs.getString(1));
                }
            }
        } catch (Exception e) {
            // ignore: fall through
        }
        return true;
    }

    private List<String> tableColumns(Connection conn, String database, String table) throws Exception {
        List<String> cols = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT column_name FROM information_schema.columns WHERE table_schema = ? AND table_name = ? ORDER BY ordinal_position")) {
            ps.setString(1, database);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    cols.add(rs.getString(1));
                }
            }
        }
        return cols;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapField(Map<String, Object> body, String key) {
        Object o = body.get(key);
        if (o instanceof Map) {
            return (Map<String, Object>) o;
        }
        return new LinkedHashMap<>();
    }

    public Map<String, Object> insertRow(String connId, Map<String, Object> body) {
        ConnectionConfig c = mysqlConn(connId);
        String database = str(body.get("database"));
        String table = str(body.get("table"));
        Map<String, Object> values = mapField(body, "values");
        long start = System.currentTimeMillis();
        String auditSql = "INSERT INTO " + quoteId(database) + "." + quoteId(table);
        try (Connection conn = open(c, database)) {
            List<String> cols = tableColumns(conn, database, table);
            if (cols.isEmpty()) {
                throw new ApiException("表不存在: " + table);
            }
            List<String> names = new ArrayList<>();
            List<Object> vals = new ArrayList<>();
            for (Map.Entry<String, Object> e : values.entrySet()) {
                if (!cols.contains(e.getKey())) {
                    throw new ApiException("字段不存在: " + e.getKey());
                }
                if (e.getValue() == null) {
                    continue;
                }
                names.add(e.getKey());
                vals.add(e.getValue());
            }
            String sql;
            if (names.isEmpty()) {
                sql = "INSERT INTO " + quoteId(database) + "." + quoteId(table) + " () VALUES ()";
            } else {
                StringBuilder sb = new StringBuilder("INSERT INTO ")
                        .append(quoteId(database)).append('.').append(quoteId(table)).append(" (");
                for (int i = 0; i < names.size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(quoteId(names.get(i)));
                }
                sb.append(") VALUES (");
                for (int i = 0; i < names.size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append('?');
                }
                sb.append(')');
                sql = sb.toString();
            }
            auditSql = renderSql(sql, vals);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < vals.size(); i++) {
                    ps.setString(i + 1, String.valueOf(vals.get(i)));
                }
                int n = ps.executeUpdate();
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("ok", true);
                out.put("affected", n);
                audit("表数据-新增行", c, database, auditSql, start, true, 0, n, "");
                return out;
            }
        } catch (ApiException e) {
            audit("表数据-新增行", c, database, auditSql, start, false, 0, 0, e.getMessage());
            throw e;
        } catch (Exception e) {
            audit("表数据-新增行", c, database, auditSql, start, false, 0, 0, auditErr(e));
            throw dbFail("新增记录失败", e);
        }
    }

    public Map<String, Object> updateRow(String connId, Map<String, Object> body) {
        ConnectionConfig c = mysqlConn(connId);
        String database = str(body.get("database"));
        String table = str(body.get("table"));
        Map<String, Object> keys = mapField(body, "keys");
        Map<String, Object> values = mapField(body, "values");
        if (keys.isEmpty()) {
            throw new ApiException("缺少行定位条件");
        }
        boolean allColumns = Boolean.TRUE.equals(body.get("allColumns"));
        if (values.isEmpty()) {
            throw new ApiException("没有需要更新的字段");
        }
        long start = System.currentTimeMillis();
        String auditSql = "UPDATE " + quoteId(database) + "." + quoteId(table);
        try (Connection conn = open(c, database)) {
            List<String> cols = tableColumns(conn, database, table);
            if (cols.isEmpty()) {
                throw new ApiException("表不存在: " + table);
            }
            StringBuilder sb = new StringBuilder("UPDATE ").append(quoteId(database)).append('.').append(quoteId(table)).append(" SET ");
            List<String> params = new ArrayList<>();
            int idx = 0;
            for (Map.Entry<String, Object> e : values.entrySet()) {
                if (!cols.contains(e.getKey())) {
                    throw new ApiException("字段不存在: " + e.getKey());
                }
                if (idx++ > 0) {
                    sb.append(", ");
                }
                sb.append(quoteId(e.getKey())).append(" = ?");
                params.add(e.getValue() == null ? null : String.valueOf(e.getValue()));
            }
            sb.append(" WHERE ");
            int wi = 0;
            for (Map.Entry<String, Object> e : keys.entrySet()) {
                if (!cols.contains(e.getKey())) {
                    throw new ApiException("字段不存在: " + e.getKey());
                }
                if (wi++ > 0) {
                    sb.append(" AND ");
                }
                if (allColumns) {
                    // null-safe comparison: col <=> ? (NULL matches NULL)
                    sb.append(quoteId(e.getKey())).append(" <=> ?");
                    params.add(e.getValue() == null ? null : String.valueOf(e.getValue()));
                } else if (e.getValue() == null) {
                    sb.append(quoteId(e.getKey())).append(" IS NULL");
                } else {
                    sb.append(quoteId(e.getKey())).append(" = ?");
                    params.add(String.valueOf(e.getValue()));
                }
            }
            if (allColumns) {
                // tables without a primary key: touch at most one matching row
                sb.append(" LIMIT 1");
            }
            auditSql = renderSql(sb.toString(), params);
            try (PreparedStatement ps = conn.prepareStatement(sb.toString())) {
                for (int i = 0; i < params.size(); i++) {
                    if (params.get(i) == null) {
                        ps.setNull(i + 1, java.sql.Types.VARCHAR);
                    } else {
                        ps.setString(i + 1, params.get(i));
                    }
                }
                int n = ps.executeUpdate();
                if (n == 0) {
                    throw new ApiException("没有匹配的行（可能已被修改或删除）");
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("ok", true);
                out.put("affected", n);
                audit("表数据-修改行", c, database, auditSql, start, true, 0, n, "");
                return out;
            }
        } catch (ApiException e) {
            audit("表数据-修改行", c, database, auditSql, start, false, 0, 0, e.getMessage());
            throw e;
        } catch (Exception e) {
            audit("表数据-修改行", c, database, auditSql, start, false, 0, 0, auditErr(e));
            throw dbFail("更新记录失败", e);
        }
    }

    public Map<String, Object> deleteRow(String connId, Map<String, Object> body) {
        ConnectionConfig c = mysqlConn(connId);
        String database = str(body.get("database"));
        String table = str(body.get("table"));
        Map<String, Object> keys = mapField(body, "keys");
        if (keys.isEmpty()) {
            throw new ApiException("缺少行定位条件");
        }
        boolean allColumns = Boolean.TRUE.equals(body.get("allColumns"));
        long start = System.currentTimeMillis();
        String auditSql = "DELETE FROM " + quoteId(database) + "." + quoteId(table);
        try (Connection conn = open(c, database)) {
            List<String> cols = tableColumns(conn, database, table);
            if (cols.isEmpty()) {
                throw new ApiException("表不存在: " + table);
            }
            StringBuilder sb = new StringBuilder("DELETE FROM ").append(quoteId(database)).append('.').append(quoteId(table)).append(" WHERE ");
            List<String> params = new ArrayList<>();
            int wi = 0;
            for (Map.Entry<String, Object> e : keys.entrySet()) {
                if (!cols.contains(e.getKey())) {
                    throw new ApiException("字段不存在: " + e.getKey());
                }
                if (wi++ > 0) {
                    sb.append(" AND ");
                }
                if (allColumns) {
                    // null-safe comparison: col <=> ? (NULL matches NULL)
                    sb.append(quoteId(e.getKey())).append(" <=> ?");
                    params.add(e.getValue() == null ? null : String.valueOf(e.getValue()));
                } else if (e.getValue() == null) {
                    sb.append(quoteId(e.getKey())).append(" IS NULL");
                } else {
                    sb.append(quoteId(e.getKey())).append(" = ?");
                    params.add(String.valueOf(e.getValue()));
                }
            }
            if (allColumns) {
                // tables without a primary key: touch at most one matching row
                sb.append(" LIMIT 1");
            }
            auditSql = renderSql(sb.toString(), params);
            try (PreparedStatement ps = conn.prepareStatement(sb.toString())) {
                for (int i = 0; i < params.size(); i++) {
                    ps.setString(i + 1, params.get(i));
                }
                int n = ps.executeUpdate();
                if (n == 0) {
                    throw new ApiException("没有匹配的行（可能已被修改或删除）");
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("ok", true);
                out.put("affected", n);
                audit("表数据-删除行", c, database, auditSql, start, true, 0, n, "");
                return out;
            }
        } catch (ApiException e) {
            audit("表数据-删除行", c, database, auditSql, start, false, 0, 0, e.getMessage());
            throw e;
        } catch (Exception e) {
            audit("表数据-删除行", c, database, auditSql, start, false, 0, 0, auditErr(e));
            throw dbFail("删除记录失败", e);
        }
    }

    public Map<String, Object> executeDdl(String connId, String database, String sql) {
        return executeDdl(connId, database, sql, "结构变更");
    }

    public Map<String, Object> executeDdl(String connId, String database, String sql, String source) {
        ConnectionConfig c = mysqlConn(connId);
        clearTableInfoCache(connId);
        if (sql == null || sql.isBlank()) {
            throw new ApiException("SQL 不能为空");
        }
        long start = System.currentTimeMillis();
        try (Connection conn = open(c, database == null ? "" : database);
             Statement st = conn.createStatement()) {
            st.setQueryTimeout(60);
            st.execute(sql);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("message", "执行成功");
            audit(source, c, database, sql, start, true, 0, 0, "");
            return out;
        } catch (ApiException e) {
            audit(source, c, database, sql, start, false, 0, 0, e.getMessage());
            throw e;
        } catch (Exception e) {
            audit(source, c, database, sql, start, false, 0, 0, auditErr(e));
            throw dbFail(null, e);
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castList(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List) {
            for (Object item : (List<Object>) o) {
                if (item instanceof Map) {
                    out.add((Map<String, Object>) item);
                }
            }
        }
        return out;
    }

    private static String columnDef(Map<String, Object> col) {
        String name = str(col.get("name")).trim();
        String type = str(col.get("type")).trim();
        if (name.isEmpty() || type.isEmpty()) {
            throw new ApiException("字段名和类型不能为空");
        }
        if (!type.matches("[a-zA-Z0-9_() ,]+")) {
            throw new ApiException("字段类型不合法: " + type);
        }
        boolean nullable = Boolean.TRUE.equals(col.get("nullable"));
        boolean autoInc = Boolean.TRUE.equals(col.get("autoIncrement"));
        String def = str(col.get("defaultValue")).trim();
        String comment = str(col.get("comment")).trim();
        StringBuilder sb = new StringBuilder(quoteId(name)).append(' ').append(type);
        sb.append(nullable ? " NULL" : " NOT NULL");
        if (!def.isEmpty()) {
            String up = def.toUpperCase();
            if (up.equals("NULL")) {
                sb.append(" DEFAULT NULL");
            } else if (up.equals("CURRENT_TIMESTAMP") || up.equals("CURRENT_TIMESTAMP()") || up.equals("NOW()")) {
                sb.append(" DEFAULT CURRENT_TIMESTAMP");
            } else {
                sb.append(" DEFAULT '").append(def.replace("'", "''")).append("'");
            }
        }
        if (autoInc) {
            sb.append(" AUTO_INCREMENT");
        }
        if (!comment.isEmpty()) {
            sb.append(" COMMENT '").append(comment.replace("'", "''")).append("'");
        }
        return sb.toString();
    }

    public Map<String, Object> createTable(String connId, Map<String, Object> body) {
        clearTableInfoCache(connId);
        ConnectionConfig c = mysqlConn(connId);
        String database = str(body.get("database")).trim();
        String table = str(body.get("table")).trim();
        if (database.isEmpty() || table.isEmpty()) {
            throw new ApiException("数据库名和表名不能为空");
        }
        if (!table.matches("[A-Za-z0-9_$]+")) {
            throw new ApiException("表名只能包含字母、数字、下划线和 $");
        }
        List<Map<String, Object>> cols = castList(body.get("columns"));
        if (cols.isEmpty()) {
            throw new ApiException("至少需要一个字段");
        }
        List<String> defs = new ArrayList<>();
        List<String> pks = new ArrayList<>();
        java.util.Set<String> names = new java.util.HashSet<>();
        for (Map<String, Object> col : cols) {
            String nm = str(col.get("name")).trim();
            if (nm.isEmpty() || !names.add(nm)) {
                throw new ApiException("字段名为空或重复: " + nm);
            }
            defs.add(columnDef(col));
            if (Boolean.TRUE.equals(col.get("primaryKey"))) {
                pks.add(quoteId(nm));
            }
        }
        StringBuilder sql = new StringBuilder("CREATE TABLE ")
                .append(quoteId(database)).append('.').append(quoteId(table)).append(" (\n  ")
                .append(String.join(",\n  ", defs));
        if (!pks.isEmpty()) {
            sql.append(",\n  PRIMARY KEY (").append(String.join(", ", pks)).append(")");
        }
        sql.append("\n) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        String comment = str(body.get("comment")).trim();
        if (!comment.isEmpty()) {
            sql.append(" COMMENT='").append(comment.replace("'", "''")).append("'");
        }
        return executeDdl(connId, database, sql.toString(), "新建表");
    }

    public Map<String, Object> alterTable(String connId, Map<String, Object> body) {
        clearTableInfoCache(connId);
        String database = str(body.get("database")).trim();
        String table = str(body.get("table")).trim();
        List<Map<String, Object>> orig = castList(body.get("originalColumns"));
        List<Map<String, Object>> cols = castList(body.get("columns"));
        if (table.isEmpty() || cols.isEmpty()) {
            throw new ApiException("表名和字段不能为空");
        }
        Map<String, Map<String, Object>> origMap = new LinkedHashMap<>();
        for (Map<String, Object> o : orig) {
            origMap.put(str(o.get("name")).trim(), o);
        }
        Map<String, Map<String, Object>> newMap = new LinkedHashMap<>();
        for (Map<String, Object> o : cols) {
            String nm = str(o.get("name")).trim();
            if (nm.isEmpty()) {
                throw new ApiException("字段名不能为空");
            }
            if (newMap.put(nm, o) != null) {
                throw new ApiException("字段名重复: " + nm);
            }
        }
        String q = quoteId(database) + "." + quoteId(table);
        List<String> stmts = new ArrayList<>();
        for (String name : origMap.keySet()) {
            if (!newMap.containsKey(name)) {
                stmts.add("ALTER TABLE " + q + " DROP COLUMN " + quoteId(name));
            }
        }
        for (String name : newMap.keySet()) {
            Map<String, Object> n = newMap.get(name);
            Map<String, Object> o = origMap.get(name);
            String def = columnDef(n);
            if (o == null) {
                stmts.add("ALTER TABLE " + q + " ADD COLUMN " + def);
            } else {
                String oa = str(o.get("type")).trim();
                String na = str(n.get("type")).trim();
                boolean oc = Boolean.TRUE.equals(o.get("nullable"));
                boolean nc = Boolean.TRUE.equals(n.get("nullable"));
                String od = str(o.get("defaultValue")).trim();
                String nd = str(n.get("defaultValue")).trim();
                String ocm = str(o.get("comment")).trim();
                String ncm = str(n.get("comment")).trim();
                boolean oai = Boolean.TRUE.equals(o.get("autoIncrement"));
                boolean nai = Boolean.TRUE.equals(n.get("autoIncrement"));
                if (!oa.equals(na) || oc != nc || !od.equals(nd) || !ocm.equals(ncm) || oai != nai) {
                    stmts.add("ALTER TABLE " + q + " MODIFY COLUMN " + def);
                }
            }
        }
        if (stmts.isEmpty()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("message", "没有修改");
            return out;
        }
        for (String stmt : stmts) {
            executeDdl(connId, database, stmt, "修改表结构");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("message", "已执行 " + stmts.size() + " 条结构变更");
        return out;
    }

    public Map<String, Object> createDatabase(String connId, Map<String, Object> body) {
        String database = str(body.get("database")).trim();
        if (database.isEmpty() || !database.matches("[A-Za-z0-9_$]+")) {
            throw new ApiException("数据库名只能包含字母、数字、下划线和 $");
        }
        String charset = str(body.get("charset")).trim();
        String collation = str(body.get("collation")).trim();
        StringBuilder sql = new StringBuilder("CREATE DATABASE ").append(quoteId(database));
        if (!collation.isEmpty()) {
            String cs = charset.isEmpty() ? charsetOf(collation) : charset;
            if (!cs.matches("[A-Za-z0-9_]+")) {
                throw new ApiException("字符集不合法: " + cs);
            }
            if (!collation.matches("[A-Za-z0-9_]+")) {
                throw new ApiException("排序规则不合法: " + collation);
            }
            sql.append(" DEFAULT CHARACTER SET ").append(cs).append(" COLLATE ").append(collation);
        } else if (!charset.isEmpty()) {
            if (!charset.matches("[A-Za-z0-9_]+")) {
                throw new ApiException("字符集不合法: " + charset);
            }
            sql.append(" DEFAULT CHARACTER SET ").append(charset);
        } else {
            sql.append(" DEFAULT CHARACTER SET utf8mb4");
        }
        return executeDdl(connId, "", sql.toString(), "新建数据库");
    }

    public Map<String, Object> charsets(String connId) {
        ConnectionConfig c = mysqlConn(connId);
        String serverCharset = "";
        String serverCollation = "";
        Map<String, String> defaultColl = new LinkedHashMap<>();
        Map<String, List<String>> colls = new LinkedHashMap<>();
        try (Connection conn = open(c, "")) {
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT @@character_set_server, @@collation_server")) {
                if (rs.next()) {
                    serverCharset = str(rs.getString(1));
                    serverCollation = str(rs.getString(2));
                }
            }
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT character_set_name, default_collate_name FROM information_schema.character_sets ORDER BY character_set_name")) {
                while (rs.next()) {
                    String cs = rs.getString(1);
                    defaultColl.put(cs, str(rs.getString(2)));
                    colls.put(cs, new ArrayList<>());
                }
            }
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT collation_name, character_set_name FROM information_schema.collations ORDER BY character_set_name, is_default DESC, collation_name")) {
                while (rs.next()) {
                    colls.computeIfAbsent(rs.getString(2), k -> new ArrayList<>()).add(rs.getString(1));
                }
            }
        } catch (Exception e) {
            throw dbFail("读取字符集列表失败", e);
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : colls.entrySet()) {
            if (e.getValue().isEmpty()) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", e.getKey());
            m.put("defaultCollation", defaultColl.getOrDefault(e.getKey(), ""));
            m.put("collations", e.getValue());
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("serverCharset", serverCharset);
        out.put("serverCollation", serverCollation);
        out.put("charsets", list);
        return out;
    }

    public Map<String, Object> renameTable(String connId, Map<String, Object> body) {
        String database = str(body.get("database")).trim();
        String from = str(body.get("from")).trim();
        String to = str(body.get("to")).trim();
        if (from.isEmpty() || to.isEmpty() || !to.matches("[A-Za-z0-9_$]+")) {
            throw new ApiException("表名不合法");
        }
        return executeDdl(connId, database, "RENAME TABLE " + quoteId(database) + "." + quoteId(from) + " TO " + quoteId(database) + "." + quoteId(to), "重命名表");
    }

    public Map<String, Object> truncateTable(String connId, Map<String, Object> body) {
        String database = str(body.get("database")).trim();
        String table = str(body.get("table")).trim();
        return executeDdl(connId, database, "TRUNCATE TABLE " + quoteId(database) + "." + quoteId(table), "清空表");
    }

    public Map<String, Object> emptyTable(String connId, Map<String, Object> body) {
        String database = str(body.get("database")).trim();
        String table = str(body.get("table")).trim();
        return executeDdl(connId, database, "DELETE FROM " + quoteId(database) + "." + quoteId(table), "清空表");
    }

    public Map<String, Object> dropObject(String connId, Map<String, Object> body) {
        String database = str(body.get("database")).trim();
        String name = str(body.get("name")).trim();
        String kind = str(body.get("kind")).trim().toLowerCase();
        if (name.isEmpty()) {
            throw new ApiException("对象名不能为空");
        }
        String sql;
        switch (kind) {
            case "table" -> sql = "DROP TABLE " + quoteId(database) + "." + quoteId(name);
            case "view" -> sql = "DROP VIEW " + quoteId(database) + "." + quoteId(name);
            case "database" -> sql = "DROP DATABASE " + quoteId(database);
            default -> throw new ApiException("不支持的删除类型: " + kind);
        }
        return executeDdl(connId, "database".equals(kind) ? "" : database, sql, "删除对象");
    }

    public Map<String, Object> dump(String connId, String database, String table) {
        return dump(connId, database, table, "all");
    }

    public Map<String, Object> dump(String connId, String database, String table, String mode) {
        ConnectionConfig c = mysqlConn(connId);
        boolean structureOnly = "structure".equalsIgnoreCase(mode == null ? "" : mode.trim());
        if (database == null || database.isBlank()) {
            throw new ApiException("数据库名不能为空");
        }
        StringBuilder sb = new StringBuilder();
        sb.append("-- Mode: ").append(structureOnly ? "structure only" : "structure and data").append("\n");
        sb.append("-- OpsTool SQL dump\n-- Database: ").append(database).append("\n\n");
        try (Connection conn = open(c, database)) {
            List<String> tables = new ArrayList<>();
            if (table != null && !table.isBlank()) {
                tables.add(table);
            } else {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT table_name FROM information_schema.tables WHERE table_schema = ? AND table_type = 'BASE TABLE' ORDER BY table_name")) {
                    ps.setString(1, database);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            tables.add(rs.getString(1));
                        }
                    }
                }
            }
            for (String t : tables) {
                String q = quoteId(database) + "." + quoteId(t);
                String ddl = "";
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SHOW CREATE TABLE " + q)) {
                    if (rs.next()) {
                        ddl = rs.getString(2);
                    }
                }
                sb.append("-- ----------------------------\n-- Table structure for ").append(t)
                        .append("\n-- ----------------------------\n").append(ddl).append(";\n\n");
                if (structureOnly) {
                    continue;
                }
                List<String> cols = tableColumns(conn, database, t);
                if (cols.isEmpty()) {
                    continue;
                }
                List<String> inserts = new ArrayList<>();
                int count = 0;
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT * FROM " + q)) {
                    while (rs.next() && count < 5000) {
                        StringBuilder row = new StringBuilder("INSERT INTO ").append(q).append(" (");
                        for (int i = 0; i < cols.size(); i++) {
                            if (i > 0) {
                                row.append(", ");
                            }
                            row.append(quoteId(cols.get(i)));
                        }
                        row.append(") VALUES (");
                        for (int i = 1; i <= cols.size(); i++) {
                            if (i > 1) {
                                row.append(", ");
                            }
                            String v = rs.getString(i);
                            row.append(v == null ? "NULL" : quoteSql(v));
                        }
                        row.append(");");
                        inserts.add(row.toString());
                        count++;
                    }
                }
                if (!inserts.isEmpty()) {
                    sb.append("-- Records of ").append(t).append("\n").append(String.join("\n", inserts)).append("\n\n");
                }
                if (count >= 5000) {
                    sb.append("-- 注意：该表导出已达到 5000 行上限\n\n");
                }
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("导出 SQL 失败", e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        String base = database + (table != null && !table.isBlank() ? "." + table : "");
        String filename = base + (structureOnly ? "-structure" : "") + ".sql";
        out.put("filename", filename);
        out.put("content", sb.toString());
        out.put("mode", structureOnly ? "structure" : "all");
        return out;
    }

    private static String quoteSql(String v) {
        return "'" + v.replace("\\", "\\\\").replace("'", "\\'")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\u0000", "\\0") + "'";
    }

    public Map<String, Object> runScript(String connId, String database, String sql) {
        ConnectionConfig c = mysqlConn(connId);
        if (sql == null || sql.isBlank()) {
            throw new ApiException("SQL 脚本为空");
        }
        long start = System.currentTimeMillis();
        try (Connection conn = open(c, database == null ? "" : database, true);
             Statement st = conn.createStatement()) {
            st.setQueryTimeout(180);
            boolean has = st.execute(sql);
            int updates = 0;
            int results = 0;
            while (true) {
                if (has) {
                    results++;
                } else {
                    int uc = st.getUpdateCount();
                    if (uc == -1) {
                        break;
                    }
                    updates += Math.max(uc, 0);
                }
                has = st.getMoreResults();
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("message", "脚本执行完成：影响 " + updates + " 行" + (results > 0 ? "，返回 " + results + " 个结果集" : ""));
            audit("脚本执行", c, database, sql, start, true, results, updates, "");
            return out;
        } catch (ApiException e) {
            audit("脚本执行", c, database, sql, start, false, 0, 0, e.getMessage());
            throw e;
        } catch (Exception e) {
            audit("脚本执行", c, database, sql, start, false, 0, 0, auditErr(e));
            throw dbFail("执行脚本失败", e);
        }
    }

    public Map<String, Object> columnsMap(String connId, String database) {
        ConnectionConfig c = mysqlConn(connId);
        Map<String, List<String>> map = new LinkedHashMap<>();
        try (Connection conn = open(c, "");
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT table_name, column_name FROM information_schema.columns " +
                             "WHERE table_schema = ? ORDER BY table_name, ordinal_position")) {
            ps.setString(1, database);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        } catch (Exception e) {
            throw dbFail("获取字段列表失败", e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("columns", map);
        return out;
    }

    // ==================== structured filter & sort (Navicat-style criteria) ====================

    private static final ObjectMapper JSON = new ObjectMapper();

    private static String sqlValue(String v) {
        String t = v == null ? "" : v;
        return "'" + t.replace("\\", "\\\\").replace("'", "''") + "'";
    }

    /** Escape LIKE wildcards so the value is matched literally. */
    private static String escapeLike(String v) {
        return (v == null ? "" : v).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static List<String> splitList(String v) {
        List<String> out = new ArrayList<>();
        if (v == null) {
            return out;
        }
        for (String p : v.split("[,，]")) {
            String t = p.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    private static String joinSqlValues(List<String> vals) {
        List<String> parts = new ArrayList<>();
        for (String v : vals) {
            parts.add(sqlValue(v));
        }
        return String.join(", ", parts);
    }

    /**
     * Build a WHERE fragment from a JSON array of conditions:
     * [{"logic":"AND","field":"status","op":"contains","value":"paid"},{"logic":"OR",...}]
     * "logic" links a condition to the previous one (AND / OR). Field names are validated against the real columns.
     */
    private static String buildFilterWhere(String json, List<String> cols) {
        if (json == null || json.isBlank()) {
            return "";
        }
        JsonNode arr;
        try {
            arr = JSON.readTree(json);
        } catch (Exception e) {
            throw new ApiException("筛选条件格式错误");
        }
        if (arr == null || !arr.isArray()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (JsonNode f : arr) {
            String field = f.path("field").asText("").trim();
            String op = f.path("op").asText("").trim();
            String val = f.hasNonNull("value") ? f.path("value").asText("") : "";
            String val2 = f.hasNonNull("value2") ? f.path("value2").asText("") : "";
            boolean or = "OR".equalsIgnoreCase(f.path("logic").asText("AND"));
            if (op.isEmpty()) {
                continue;
            }
            String cond;
            if ("custom".equals(op)) {
                cond = val.trim();
                if (cond.isEmpty()) {
                    continue;
                }
            } else {
                if (field.isEmpty()) {
                    continue;
                }
                if (!cols.contains(field)) {
                    throw new ApiException("筛选字段不存在: " + field);
                }
                String col = quoteId(field);
                switch (op) {
                    case "eq": cond = col + " = " + sqlValue(val); break;
                    case "ne": cond = col + " <> " + sqlValue(val); break;
                    case "gt": cond = col + " > " + sqlValue(val); break;
                    case "gte": cond = col + " >= " + sqlValue(val); break;
                    case "lt": cond = col + " < " + sqlValue(val); break;
                    case "lte": cond = col + " <= " + sqlValue(val); break;
                    case "contains": cond = col + " LIKE " + sqlValue("%" + escapeLike(val) + "%"); break;
                    case "ncontains": cond = col + " NOT LIKE " + sqlValue("%" + escapeLike(val) + "%"); break;
                    case "starts": cond = col + " LIKE " + sqlValue(escapeLike(val) + "%"); break;
                    case "nstarts": cond = col + " NOT LIKE " + sqlValue(escapeLike(val) + "%"); break;
                    case "ends": cond = col + " LIKE " + sqlValue("%" + escapeLike(val)); break;
                    case "nends": cond = col + " NOT LIKE " + sqlValue("%" + escapeLike(val)); break;
                    case "isnull": cond = col + " IS NULL"; break;
                    case "notnull": cond = col + " IS NOT NULL"; break;
                    case "isempty": cond = col + " = ''"; break;
                    case "notempty": cond = col + " <> ''"; break;
                    case "between":
                    case "nbetween": {
                        String b = val2.trim().isEmpty() ? val : val2;
                        cond = col + (op.equals("between") ? " BETWEEN " : " NOT BETWEEN ") + sqlValue(val) + " AND " + sqlValue(b);
                        break;
                    }
                    case "in":
                    case "nin": {
                        List<String> vs = splitList(val);
                        if (vs.isEmpty()) {
                            continue;
                        }
                        cond = col + (op.equals("in") ? " IN (" : " NOT IN (") + joinSqlValues(vs) + ")";
                        break;
                    }
                    default:
                        throw new ApiException("不支持的筛选运算符: " + op);
                }
            }
            if (sb.length() > 0) {
                sb.append(or ? " OR " : " AND ");
            }
            sb.append('(').append(cond).append(')');
        }
        return sb.toString();
    }

    /** Build "col ASC, col2 DESC" from [{"field":"col","dir":"ASC"},{"field":"col2","dir":"DESC"}]. */
    private static String buildSortOrder(String json, List<String> cols) {
        if (json == null || json.isBlank()) {
            return "";
        }
        JsonNode arr;
        try {
            arr = JSON.readTree(json);
        } catch (Exception e) {
            throw new ApiException("排序规则格式错误");
        }
        if (arr == null || !arr.isArray()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (JsonNode s : arr) {
            String field = s.path("field").asText("").trim();
            if (field.isEmpty()) {
                continue;
            }
            if (!cols.contains(field)) {
                throw new ApiException("排序字段不存在: " + field);
            }
            String dir = "DESC".equalsIgnoreCase(s.path("dir").asText("ASC")) ? "DESC" : "ASC";
            parts.add(quoteId(field) + " " + dir);
        }
        return String.join(", ", parts);
    }

    /** Distinct non-null values of one column (for the filter value dropdown). */
    public Map<String, Object> columnValues(String connId, String database, String table, String column, int limit) {
        ConnectionConfig c = mysqlConn(connId);
        String dbName = database == null ? "" : database.trim();
        String tbl = table == null ? "" : table.trim();
        String col = column == null ? "" : column.trim();
        if (dbName.isEmpty() || tbl.isEmpty() || col.isEmpty()) {
            throw new ApiException("数据库、表和字段不能为空");
        }
        int lim = Math.max(1, Math.min(limit <= 0 ? 200 : limit, 500));
        try (Connection conn = open(c, dbName)) {
            List<String> cols = tableColumns(conn, dbName, tbl);
            if (cols.isEmpty()) {
                throw new ApiException("表不存在: " + tbl);
            }
            if (!cols.contains(col)) {
                throw new ApiException("字段不存在: " + col);
            }
            List<String> vals = new ArrayList<>();
            String qc = quoteId(col);
            String sql = "SELECT DISTINCT " + qc + " FROM " + quoteId(dbName) + "." + quoteId(tbl)
                    + " WHERE " + qc + " IS NOT NULL ORDER BY " + qc + " LIMIT " + lim;
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    vals.add(rs.getString(1));
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("values", vals);
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("读取字段值失败", e);
        }
    }

    // ==================== table designer (Navicat-style) ====================

    public Map<String, Object> tableDesign(String connId, String database, String table) {
        ConnectionConfig c = mysqlConn(connId);
        String dbName = str(database).trim();
        String tbl = str(table).trim();
        if (dbName.isEmpty() || tbl.isEmpty()) {
            throw new ApiException("数据库名和表名不能为空");
        }
        try (Connection conn = open(c, dbName)) {
            int[] ver = serverVersion(conn);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("database", dbName);
            out.put("table", tbl);
            out.put("serverVersion", ver[0] + "." + ver[1] + "." + ver[2]);
            out.put("supportsCheck", supportsCheck(ver));
            out.put("supportsInvisible", ver[0] >= 8);
            out.put("design", loadDesign(conn, dbName, tbl, ver));
            out.put("triggers", loadTriggers(conn, dbName, tbl));
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("获取表设计信息失败", e);
        }
    }

    public Map<String, Object> designPreview(String connId, Map<String, Object> body) {
        ConnectionConfig c = mysqlConn(connId);
        String dbName = str(body.get("database")).trim();
        String tbl = str(body.get("table")).trim();
        boolean isNew = bool(body.get("isNew")) || tbl.isEmpty();
        Map<String, Object> design = mapOf(body.get("design"));
        List<String> stmts;
        try (Connection conn = open(c, dbName)) {
            int[] ver = serverVersion(conn);
            Map<String, Object> current = isNew ? null : loadDesign(conn, dbName, tbl, ver);
            stmts = buildDesignSql(dbName, tbl, current, design, ver);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("生成 SQL 失败", e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("statements", stmts);
        out.put("sql", stmts.isEmpty() ? "" : String.join(";\n\n", stmts) + ";");
        return out;
    }

    public Map<String, Object> designApply(String connId, Map<String, Object> body) {
        clearTableInfoCache(connId);
        ConnectionConfig c = mysqlConn(connId);
        String dbName = str(body.get("database")).trim();
        String tbl = str(body.get("table")).trim();
        boolean isNew = bool(body.get("isNew")) || tbl.isEmpty();
        Map<String, Object> design = mapOf(body.get("design"));
        List<String> stmts;
        try (Connection conn = open(c, dbName)) {
            int[] ver = serverVersion(conn);
            Map<String, Object> current = isNew ? null : loadDesign(conn, dbName, tbl, ver);
            stmts = buildDesignSql(dbName, tbl, current, design, ver);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("生成 SQL 失败", e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("statements", stmts);
        if (stmts.isEmpty()) {
            out.put("ok", true);
            out.put("message", "没有修改");
            return out;
        }
        try (Connection conn = open(c, dbName); Statement st = conn.createStatement()) {
            st.setQueryTimeout(120);
            for (String s : stmts) {
                long t0 = System.currentTimeMillis();
                try {
                    st.execute(s);
                    audit("表设计器", c, dbName, s, t0, true, 0, 0, "");
                } catch (Exception ex) {
                    audit("表设计器", c, dbName, s, t0, false, 0, 0, auditErr(ex));
                    throw ex;
                }
            }
        } catch (Exception e) {
            throw dbFail("执行失败", e);
        }
        out.put("ok", true);
        out.put("message", isNew ? "表已创建" : "已执行 " + stmts.size() + " 条结构变更");
        return out;
    }

    private static int[] serverVersion(Connection conn) {
        String v = "";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT VERSION()")) {
            if (rs.next()) {
                v = rs.getString(1);
            }
        } catch (Exception e) {
            // ignore
        }
        int[] out = {0, 0, 0};
        if (v == null) {
            return out;
        }
        Matcher m = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?").matcher(v);
        if (m.find()) {
            out[0] = Integer.parseInt(m.group(1));
            out[1] = Integer.parseInt(m.group(2));
            out[2] = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
        }
        return out;
    }

    private static boolean supportsCheck(int[] ver) {
        if (ver[0] >= 10) {
            return true;
        }
        return ver[0] > 8 || (ver[0] == 8 && (ver[1] > 0 || ver[2] >= 16));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(Object o) {
        if (o instanceof Map) {
            return (Map<String, Object>) o;
        }
        return new LinkedHashMap<>();
    }

    private static boolean bool(Object o) {
        if (o instanceof Boolean) {
            return (Boolean) o;
        }
        if (o instanceof Number) {
            return ((Number) o).intValue() != 0;
        }
        return "true".equalsIgnoreCase(str(o));
    }

    private static List<String> strList(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List) {
            for (Object it : (List<?>) o) {
                String s = str(it).trim();
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    private static String charsetOf(String collation) {
        if (collation == null) {
            return "";
        }
        int i = collation.indexOf('_');
        return i > 0 ? collation.substring(0, i) : collation;
    }

    private static boolean containsIgnoreCase(List<String> list, String v) {
        for (String s : list) {
            if (s.equalsIgnoreCase(v)) {
                return true;
            }
        }
        return false;
    }

    private static boolean pkEquals(List<String> a, List<String> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).equalsIgnoreCase(b.get(i))) {
                return false;
            }
        }
        return true;
    }

    private Map<String, Object> loadDesign(Connection conn, String db, String tbl, int[] ver) throws Exception {
        Map<String, Object> options = new LinkedHashMap<>();
        String tableCollation = "";
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT engine, auto_increment, table_collation, table_comment, row_format FROM information_schema.tables WHERE table_schema = ? AND table_name = ?")) {
            ps.setString(1, db);
            ps.setString(2, tbl);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new ApiException("表不存在: " + tbl);
                }
                options.put("engine", str(rs.getString("engine")));
                Object ai = rs.getObject("auto_increment");
                options.put("autoIncrement", ai == null ? null : ((Number) ai).longValue());
                tableCollation = str(rs.getString("table_collation"));
                options.put("collation", tableCollation);
                options.put("charset", charsetOf(tableCollation));
                options.put("comment", str(rs.getString("table_comment")));
                options.put("rowFormat", str(rs.getString("row_format")));
            }
        }
        String tableCharset = charsetOf(tableCollation);

        List<Map<String, Object>> columns = new ArrayList<>();
        List<String> primaryKey = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT column_name, data_type, column_type, is_nullable, column_default, extra, column_key, column_comment, character_set_name, collation_name, generation_expression " +
                        "FROM information_schema.columns WHERE table_schema = ? AND table_name = ? ORDER BY ordinal_position")) {
            ps.setString(1, db);
            ps.setString(2, tbl);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("column_name");
                    String dataType = str(rs.getString("data_type")).toLowerCase();
                    String columnType = str(rs.getString("column_type"));
                    String len = "";
                    String dec = "";
                    String rest = "";
                    Matcher m = Pattern.compile("^[A-Za-z0-9_]+(?:\\((.*)\\))?(.*)$").matcher(columnType);
                    if (m.find()) {
                        String inside = m.group(1);
                        rest = str(m.group(2));
                        if (inside != null) {
                            if (dataType.equals("enum") || dataType.equals("set")) {
                                len = inside;
                            } else {
                                String[] parts = inside.split(",", -1);
                                len = parts[0].trim();
                                if (parts.length > 1) {
                                    dec = parts[1].trim();
                                }
                            }
                        }
                    }
                    String extra = str(rs.getString("extra"));
                    String extraLow = extra.toLowerCase();
                    String def = rs.getString("column_default");
                    String defaultType;
                    String defaultValue = "";
                    if (def == null) {
                        defaultType = "NO".equalsIgnoreCase(rs.getString("is_nullable")) ? "NONE" : "NULL";
                    } else if (def.toUpperCase().startsWith("CURRENT_TIMESTAMP")) {
                        defaultType = "CURRENT_TIMESTAMP";
                        defaultValue = def;
                    } else {
                        defaultType = "CUSTOM";
                        defaultValue = def;
                    }
                    String onUpdate = "";
                    Matcher om = Pattern.compile("on update (CURRENT_TIMESTAMP(?:\\(\\d\\))?)", Pattern.CASE_INSENSITIVE).matcher(extra);
                    if (om.find()) {
                        onUpdate = om.group(1).toUpperCase();
                    }
                    boolean generated = extraLow.contains("virtual generated") || extraLow.contains("stored generated");
                    String colCharset = str(rs.getString("character_set_name"));
                    String colCollation = str(rs.getString("collation_name"));

                    Map<String, Object> col = new LinkedHashMap<>();
                    col.put("name", name);
                    col.put("type", dataType);
                    col.put("length", len);
                    col.put("decimals", dec);
                    col.put("notNull", "NO".equalsIgnoreCase(rs.getString("is_nullable")));
                    col.put("autoIncrement", extraLow.contains("auto_increment"));
                    col.put("unsigned", rest.toLowerCase().contains("unsigned"));
                    col.put("zerofill", rest.toLowerCase().contains("zerofill"));
                    col.put("defaultType", defaultType);
                    col.put("defaultValue", defaultValue);
                    col.put("onUpdate", onUpdate);
                    col.put("comment", str(rs.getString("column_comment")));
                    col.put("charset", colCharset.isEmpty() || colCharset.equals(tableCharset) ? "" : colCharset);
                    col.put("collation", colCollation.isEmpty() || colCollation.equals(tableCollation) ? "" : colCollation);
                    col.put("generated", generated);
                    col.put("genExpr", str(rs.getString("generation_expression")));
                    col.put("genType", extraLow.contains("stored generated") ? "STORED" : (generated ? "VIRTUAL" : ""));
                    columns.add(col);
                    if ("PRI".equalsIgnoreCase(rs.getString("column_key"))) {
                        primaryKey.add(name);
                    }
                }
            }
        }

        List<Map<String, Object>> indexes = new ArrayList<>();
        List<String> pkFromStats = new ArrayList<>();
        loadIndexes(conn, db, tbl, indexes, pkFromStats);
        if (!pkFromStats.isEmpty()) {
            primaryKey = pkFromStats;
        }

        List<Map<String, Object>> fks = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT k.constraint_name, k.column_name, k.referenced_table_schema, k.referenced_table_name, k.referenced_column_name, r.update_rule, r.delete_rule " +
                        "FROM information_schema.key_column_usage k " +
                        "JOIN information_schema.referential_constraints r ON r.constraint_schema = k.constraint_schema AND r.constraint_name = k.constraint_name AND r.table_name = k.table_name " +
                        "WHERE k.table_schema = ? AND k.table_name = ? AND k.referenced_table_name IS NOT NULL " +
                        "ORDER BY k.constraint_name, k.ordinal_position")) {
            ps.setString(1, db);
            ps.setString(2, tbl);
            try (ResultSet rs = ps.executeQuery()) {
                Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
                while (rs.next()) {
                    String nm = rs.getString("constraint_name");
                    Map<String, Object> fk = byName.get(nm);
                    if (fk == null) {
                        fk = new LinkedHashMap<>();
                        fk.put("name", nm);
                        fk.put("columns", new ArrayList<String>());
                        fk.put("refSchema", str(rs.getString("referenced_table_schema")));
                        fk.put("refTable", str(rs.getString("referenced_table_name")));
                        fk.put("refColumns", new ArrayList<String>());
                        fk.put("onDelete", str(rs.getString("delete_rule")));
                        fk.put("onUpdate", str(rs.getString("update_rule")));
                        byName.put(nm, fk);
                    }
                    ((List<String>) fk.get("columns")).add(str(rs.getString("column_name")));
                    ((List<String>) fk.get("refColumns")).add(str(rs.getString("referenced_column_name")));
                }
                fks.addAll(byName.values());
            }
        } catch (Exception e) {
            // ignore: foreign key metadata unavailable
        }

        List<Map<String, Object>> checks = new ArrayList<>();
        if (supportsCheck(ver)) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT tc.constraint_name, cc.check_clause FROM information_schema.table_constraints tc " +
                            "JOIN information_schema.check_constraints cc ON cc.constraint_schema = tc.constraint_schema AND cc.constraint_name = tc.constraint_name " +
                            "WHERE tc.table_schema = ? AND tc.table_name = ? AND tc.constraint_type = 'CHECK' ORDER BY tc.constraint_name")) {
                ps.setString(1, db);
                ps.setString(2, tbl);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> ck = new LinkedHashMap<>();
                        ck.put("name", rs.getString("constraint_name"));
                        ck.put("expression", str(rs.getString("check_clause")));
                        checks.add(ck);
                    }
                }
            } catch (Exception e) {
                // ignore
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("columns", columns);
        out.put("primaryKey", primaryKey);
        out.put("indexes", indexes);
        out.put("foreignKeys", fks);
        out.put("checks", checks);
        out.put("options", options);
        return out;
    }

    @SuppressWarnings("unchecked")
    private void loadIndexes(Connection conn, String db, String tbl, List<Map<String, Object>> indexes, List<String> pk) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT index_name, seq_in_index, column_name, expression, non_unique, index_type, collation, index_comment, is_visible, cardinality " +
                        "FROM information_schema.statistics WHERE table_schema = ? AND table_name = ? ORDER BY index_name, seq_in_index")) {
            ps.setString(1, db);
            ps.setString(2, tbl);
            try (ResultSet rs = ps.executeQuery()) {
                Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
                while (rs.next()) {
                    String idxName = rs.getString("index_name");
                    String colName = rs.getString("column_name");
                    String expr = rs.getString("expression");
                    boolean nonUnique = rs.getInt("non_unique") != 0;
                    String idxType = str(rs.getString("index_type")).toUpperCase();
                    String order = "D".equalsIgnoreCase(rs.getString("collation")) ? "DESC" : "ASC";
                    if ("PRIMARY".equals(idxName)) {
                        if (colName != null) {
                            pk.add(colName);
                        }
                        continue;
                    }
                    Map<String, Object> ix = byName.get(idxName);
                    if (ix == null) {
                        ix = new LinkedHashMap<>();
                        String type;
                        if ("FULLTEXT".equals(idxType)) {
                            type = "FULLTEXT";
                        } else if ("SPATIAL".equals(idxType)) {
                            type = "SPATIAL";
                        } else {
                            type = nonUnique ? "NORMAL" : "UNIQUE";
                        }
                        Object card = rs.getObject("cardinality");
                        ix.put("name", idxName);
                        ix.put("type", type);
                        ix.put("method", ("FULLTEXT".equals(type) || "SPATIAL".equals(type)) ? "" : idxType);
                        ix.put("columns", new ArrayList<Map<String, Object>>());
                        ix.put("comment", str(rs.getString("index_comment")));
                        ix.put("invisible", "NO".equalsIgnoreCase(str(rs.getString("is_visible"))));
                        ix.put("cardinality", card == null ? null : ((Number) card).longValue());
                        byName.put(idxName, ix);
                    }
                    Map<String, Object> part = new LinkedHashMap<>();
                    if (colName == null && expr != null) {
                        part.put("column", expr);
                        part.put("expr", true);
                    } else {
                        part.put("column", str(colName));
                        part.put("expr", false);
                    }
                    part.put("order", order);
                    ((List<Map<String, Object>>) ix.get("columns")).add(part);
                }
                indexes.addAll(byName.values());
            }
            return;
        } catch (Exception e) {
            // fall back to SHOW INDEX (MySQL 5.x)
        }
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SHOW INDEX FROM " + quoteId(db) + "." + quoteId(tbl))) {
            Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
            while (rs.next()) {
                String idxName = rs.getString("Key_name");
                String colName = rs.getString("Column_name");
                boolean nonUnique = rs.getInt("Non_unique") != 0;
                String idxType = str(rs.getString("Index_type")).toUpperCase();
                String order = "D".equalsIgnoreCase(rs.getString("Collation")) ? "DESC" : "ASC";
                if ("PRIMARY".equals(idxName)) {
                    if (colName != null) {
                        pk.add(colName);
                    }
                    continue;
                }
                Map<String, Object> ix = byName.get(idxName);
                if (ix == null) {
                    ix = new LinkedHashMap<>();
                    String type;
                    if ("FULLTEXT".equals(idxType)) {
                        type = "FULLTEXT";
                    } else if ("SPATIAL".equals(idxType)) {
                        type = "SPATIAL";
                    } else {
                        type = nonUnique ? "NORMAL" : "UNIQUE";
                    }
                    Object card = rs.getObject("Cardinality");
                    ix.put("name", idxName);
                    ix.put("type", type);
                    ix.put("method", ("FULLTEXT".equals(type) || "SPATIAL".equals(type)) ? "" : idxType);
                    ix.put("columns", new ArrayList<Map<String, Object>>());
                    ix.put("comment", "");
                    ix.put("invisible", false);
                    ix.put("cardinality", card == null ? null : ((Number) card).longValue());
                    byName.put(idxName, ix);
                }
                Map<String, Object> part = new LinkedHashMap<>();
                part.put("column", str(colName));
                part.put("expr", false);
                part.put("order", order);
                ((List<Map<String, Object>>) ix.get("columns")).add(part);
            }
            indexes.addAll(byName.values());
        } catch (Exception e) {
            // ignore
        }
    }

    private List<Map<String, Object>> loadTriggers(Connection conn, String db, String tbl) {
        List<Map<String, Object>> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT trigger_name, action_timing, event_manipulation, action_statement FROM information_schema.triggers WHERE trigger_schema = ? AND event_object_table = ? ORDER BY trigger_name")) {
            ps.setString(1, db);
            ps.setString(2, tbl);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> t = new LinkedHashMap<>();
                    t.put("name", rs.getString("trigger_name"));
                    t.put("timing", str(rs.getString("action_timing")));
                    t.put("event", str(rs.getString("event_manipulation")));
                    t.put("statement", str(rs.getString("action_statement")));
                    out.add(t);
                }
            }
        } catch (Exception e) {
            // ignore
        }
        return out;
    }

    private static String validateIdent(String v, String label) {
        if (v == null || !v.trim().matches("[A-Za-z0-9_]+")) {
            throw new ApiException(label + "不合法: " + (v == null ? "" : v.trim()));
        }
        return v.trim();
    }

    private static String validateRule(String rule) {
        String r = rule == null ? "" : rule.trim().toUpperCase();
        if (!r.isEmpty() && !r.matches("RESTRICT|CASCADE|SET NULL|NO ACTION|SET DEFAULT")) {
            throw new ApiException("外键规则不合法: " + rule);
        }
        return r;
    }

    private static String defaultSqlValue(String v) {
        String t = v == null ? "" : v.trim();
        if (t.isEmpty()) {
            return "''";
        }
        String up = t.toUpperCase();
        if (up.equals("NULL")) {
            return "NULL";
        }
        if (up.equals("TRUE") || up.equals("FALSE")) {
            return up;
        }
        if (up.matches("CURRENT_TIMESTAMP(\\(\\d\\))?") || up.equals("NOW()") || up.equals("CURRENT_DATE") || up.equals("CURRENT_TIME")) {
            return up;
        }
        if (t.startsWith("(") && t.endsWith(")")) {
            return t;
        }
        if (t.matches("-?\\d+(\\.\\d+)?")) {
            return t;
        }
        return "'" + t.replace("'", "''") + "'";
    }

    private String columnDesignDef(Map<String, Object> col) {
        String name = str(col.get("name")).trim();
        if (name.isEmpty()) {
            throw new ApiException("字段名不能为空");
        }
        if (name.length() > 64) {
            throw new ApiException("字段名过长: " + name);
        }
        String base = str(col.get("type")).trim().toLowerCase();
        if (!base.matches("[a-z][a-z0-9 ]*")) {
            throw new ApiException("字段 " + name + " 的类型不合法: " + base);
        }
        String len = str(col.get("length")).trim();
        String dec = str(col.get("decimals")).trim();
        StringBuilder te = new StringBuilder(base);
        boolean enumLike = base.equals("enum") || base.equals("set");
        if (enumLike) {
            if (!len.isEmpty()) {
                if (!len.matches("[A-Za-z0-9_'\" ,()\\.\\-]+")) {
                    throw new ApiException("字段 " + name + " 的枚举值不合法: " + len);
                }
                te.append('(').append(len).append(')');
            }
        } else if (!len.isEmpty()) {
            if (!len.matches("\\d{1,5}")) {
                throw new ApiException("字段 " + name + " 的长度必须为数字");
            }
            if (!dec.isEmpty()) {
                if (!dec.matches("\\d{1,5}")) {
                    throw new ApiException("字段 " + name + " 的小数点必须为数字");
                }
                te.append('(').append(len).append(',').append(dec).append(')');
            } else {
                te.append('(').append(len).append(')');
            }
        }
        boolean unsigned = bool(col.get("unsigned"));
        boolean zerofill = bool(col.get("zerofill"));
        if (unsigned || zerofill) {
            te.append(" unsigned");
        }
        if (zerofill) {
            te.append(" zerofill");
        }
        boolean notNull = bool(col.get("notNull"));
        boolean generated = bool(col.get("generated"));
        StringBuilder sb = new StringBuilder(quoteId(name)).append(' ').append(te);
        if (generated) {
            String expr = str(col.get("genExpr")).trim();
            if (expr.isEmpty()) {
                throw new ApiException("字段 " + name + " 是生成列，请填写表达式");
            }
            String genType = "STORED".equalsIgnoreCase(str(col.get("genType"))) ? "STORED" : "VIRTUAL";
            sb.append(" GENERATED ALWAYS AS (").append(expr).append(')').append(' ').append(genType);
            sb.append(notNull ? " NOT NULL" : " NULL");
        } else {
            sb.append(notNull ? " NOT NULL" : " NULL");
            String dt = str(col.get("defaultType")).trim().toUpperCase();
            String dv = str(col.get("defaultValue"));
            if ("NULL".equals(dt)) {
                if (notNull) {
                    throw new ApiException("字段 " + name + " 为 NOT NULL，默认值不能为 NULL");
                }
                sb.append(" DEFAULT NULL");
            } else if ("CURRENT_TIMESTAMP".equals(dt)) {
                String v = dv.trim().toUpperCase();
                sb.append(" DEFAULT ").append(v.matches("CURRENT_TIMESTAMP(\\(\\d\\))?") ? v : "CURRENT_TIMESTAMP");
            } else if ("CUSTOM".equals(dt)) {
                sb.append(" DEFAULT ").append(defaultSqlValue(dv));
            }
            if (bool(col.get("autoIncrement"))) {
                sb.append(" AUTO_INCREMENT");
            }
            String ou = str(col.get("onUpdate")).trim().toUpperCase();
            if (ou.startsWith("CURRENT_TIMESTAMP")) {
                sb.append(" ON UPDATE ").append(ou.matches("CURRENT_TIMESTAMP(\\(\\d\\))?") ? ou : "CURRENT_TIMESTAMP");
            }
        }
        String charset = str(col.get("charset")).trim();
        String coll = str(col.get("collation")).trim();
        if (!charset.isEmpty()) {
            if (!charset.matches("[A-Za-z0-9_]+")) {
                throw new ApiException("字段 " + name + " 的字符集不合法: " + charset);
            }
            sb.append(" CHARACTER SET ").append(charset);
        }
        if (!coll.isEmpty()) {
            if (!coll.matches("[A-Za-z0-9_]+")) {
                throw new ApiException("字段 " + name + " 的排序规则不合法: " + coll);
            }
            sb.append(" COLLATE ").append(coll);
        }
        String comment = str(col.get("comment")).trim();
        if (!comment.isEmpty()) {
            sb.append(" COMMENT '").append(comment.replace("'", "''")).append("'");
        }
        return sb.toString();
    }

    private String indexClause(Map<String, Object> ix, boolean alter) {
        String nm = str(ix.get("name")).trim();
        String type = str(ix.get("type")).trim().toUpperCase();
        if (!type.equals("UNIQUE") && !type.equals("FULLTEXT") && !type.equals("SPATIAL")) {
            type = "NORMAL";
        }
        String method = str(ix.get("method")).trim().toUpperCase();
        if (!method.equals("BTREE") && !method.equals("HASH")) {
            method = "";
        }
        List<Map<String, Object>> parts = castList(ix.get("columns"));
        List<String> keyParts = new ArrayList<>();
        for (Map<String, Object> p : parts) {
            String col = str(p.get("column")).trim();
            String order = "DESC".equalsIgnoreCase(str(p.get("order"))) ? " DESC" : " ASC";
            String kp = bool(p.get("expr")) ? "((" + col + "))" : quoteId(col);
            keyParts.add(kp + order);
        }
        StringBuilder sb = new StringBuilder();
        if (alter) {
            sb.append("ADD ");
        }
        if (type.equals("UNIQUE")) {
            sb.append(alter ? "UNIQUE INDEX " : "UNIQUE KEY ");
        } else if (type.equals("FULLTEXT")) {
            sb.append(alter ? "FULLTEXT INDEX " : "FULLTEXT KEY ");
        } else if (type.equals("SPATIAL")) {
            sb.append(alter ? "SPATIAL INDEX " : "SPATIAL KEY ");
        } else {
            sb.append(alter ? "INDEX " : "KEY ");
        }
        sb.append(quoteId(nm));
        if (!method.isEmpty() && (type.equals("NORMAL") || type.equals("UNIQUE"))) {
            sb.append(" USING ").append(method);
        }
        sb.append(" (").append(String.join(", ", keyParts)).append(')');
        String cm = str(ix.get("comment")).trim();
        if (!cm.isEmpty()) {
            sb.append(" COMMENT '").append(cm.replace("'", "''")).append("'");
        }
        if (bool(ix.get("invisible"))) {
            sb.append(" INVISIBLE");
        }
        return sb.toString();
    }

    private String fkBody(Map<String, Object> fk) {
        List<String> cols = strList(fk.get("columns"));
        List<String> rcols = strList(fk.get("refColumns"));
        List<String> qc = new ArrayList<>();
        for (String c : cols) {
            qc.add(quoteId(c));
        }
        List<String> qr = new ArrayList<>();
        for (String c : rcols) {
            qr.add(quoteId(c));
        }
        StringBuilder sb = new StringBuilder("FOREIGN KEY (");
        sb.append(String.join(", ", qc)).append(") REFERENCES ");
        sb.append(quoteId(str(fk.get("refSchema")).trim())).append('.').append(quoteId(str(fk.get("refTable")).trim())).append(" (");
        sb.append(String.join(", ", qr)).append(')');
        String del = validateRule(str(fk.get("onDelete")));
        String upd = validateRule(str(fk.get("onUpdate")));
        if (!del.isEmpty()) {
            sb.append(" ON DELETE ").append(del);
        }
        if (!upd.isEmpty()) {
            sb.append(" ON UPDATE ").append(upd);
        }
        return sb.toString();
    }

    private String optionsClause(Map<String, Object> opts) {
        List<String> parts = new ArrayList<>();
        String engine = str(opts.get("engine")).trim();
        if (!engine.isEmpty()) {
            parts.add("ENGINE=" + validateIdent(engine, "存储引擎"));
        }
        String cs = str(opts.get("charset")).trim();
        String coll = str(opts.get("collation")).trim();
        if (!cs.isEmpty() || !coll.isEmpty()) {
            String useCs = !cs.isEmpty() ? validateIdent(cs, "字符集") : validateIdent(charsetOf(coll), "字符集");
            StringBuilder t = new StringBuilder("DEFAULT CHARSET=").append(useCs);
            if (!coll.isEmpty()) {
                t.append(" COLLATE=").append(validateIdent(coll, "排序规则"));
            }
            parts.add(t.toString());
        }
        Object ai = opts.get("autoIncrement");
        if (ai != null && !str(ai).trim().isEmpty()) {
            String ais = str(ai).trim();
            if (!ais.matches("\\d{1,18}")) {
                throw new ApiException("自动递增值必须是非负整数");
            }
            parts.add("AUTO_INCREMENT=" + ais);
        }
        String rf = str(opts.get("rowFormat")).trim().toUpperCase();
        if (!rf.isEmpty() && !rf.equals("DEFAULT")) {
            if (!rf.matches("DYNAMIC|FIXED|COMPRESSED|REDUNDANT|COMPACT|PAGE")) {
                throw new ApiException("行格式不合法: " + rf);
            }
            parts.add("ROW_FORMAT=" + rf);
        }
        String cm = str(opts.get("comment")).trim();
        if (!cm.isEmpty()) {
            parts.add("COMMENT='" + cm.replace("'", "''") + "'");
        }
        return String.join(" ", parts);
    }

    private static String indexSig(Map<String, Object> ix) {
        StringBuilder sb = new StringBuilder();
        sb.append(str(ix.get("type")).toUpperCase()).append('|').append(str(ix.get("method")).toUpperCase()).append('|');
        for (Map<String, Object> p : castList(ix.get("columns"))) {
            sb.append(bool(p.get("expr")) ? "e:" : "c:").append(str(p.get("column"))).append(' ').append(str(p.get("order")).toUpperCase()).append(',');
        }
        sb.append('|').append(str(ix.get("comment"))).append('|').append(bool(ix.get("invisible")));
        return sb.toString();
    }

    private static String fkSig(Map<String, Object> fk) {
        return String.join(",", strList(fk.get("columns"))) + "->" + str(fk.get("refSchema")) + "." + str(fk.get("refTable"))
                + "(" + String.join(",", strList(fk.get("refColumns"))) + ") d=" + str(fk.get("onDelete")).toUpperCase()
                + " u=" + str(fk.get("onUpdate")).toUpperCase();
    }

    private List<String> buildDesignSql(String db, String tbl, Map<String, Object> current, Map<String, Object> design, int[] ver) {
        if (tbl.isEmpty()) {
            throw new ApiException("表名不能为空");
        }
        if (!tbl.matches("[A-Za-z0-9_$]+")) {
            throw new ApiException("表名只能包含字母、数字、下划线和 $");
        }
        List<Map<String, Object>> dCols = castList(design.get("columns"));
        if (dCols.isEmpty()) {
            throw new ApiException("至少需要一个字段");
        }
        List<String> pk = strList(design.get("primaryKey"));
        List<Map<String, Object>> idxs = castList(design.get("indexes"));
        List<Map<String, Object>> fks = castList(design.get("foreignKeys"));
        List<Map<String, Object>> checks = castList(design.get("checks"));
        Map<String, Object> opts = mapOf(design.get("options"));

        // ---- validate columns ----
        Set<String> names = new LinkedHashSet<>();
        for (Map<String, Object> col : dCols) {
            String nm = str(col.get("name")).trim();
            if (nm.isEmpty()) {
                throw new ApiException("字段名不能为空");
            }
            if (nm.length() > 64) {
                throw new ApiException("字段名过长: " + nm);
            }
            if (!names.add(nm.toLowerCase())) {
                throw new ApiException("字段名重复: " + nm);
            }
        }
        for (String p : pk) {
            if (!names.contains(p.toLowerCase())) {
                throw new ApiException("主键字段不存在: " + p);
            }
        }
        // ---- validate indexes ----
        Set<String> idxNames = new LinkedHashSet<>();
        for (Map<String, Object> ix : idxs) {
            String nm = str(ix.get("name")).trim();
            if (nm.isEmpty()) {
                throw new ApiException("索引名不能为空");
            }
            if (nm.length() > 64) {
                throw new ApiException("索引名过长: " + nm);
            }
            if (!idxNames.add(nm.toLowerCase())) {
                throw new ApiException("索引名重复: " + nm);
            }
            List<Map<String, Object>> parts = castList(ix.get("columns"));
            if (parts.isEmpty()) {
                throw new ApiException("索引 " + nm + " 至少需要一个字段");
            }
            for (Map<String, Object> part : parts) {
                String cn = str(part.get("column")).trim();
                if (cn.isEmpty()) {
                    throw new ApiException("索引 " + nm + " 存在空字段");
                }
                if (!bool(part.get("expr")) && !names.contains(cn.toLowerCase())) {
                    throw new ApiException("索引 " + nm + " 引用的字段不存在: " + cn);
                }
            }
        }
        // ---- validate foreign keys ----
        Set<String> fkNames = new LinkedHashSet<>();
        Set<String> fkFirstCols = new LinkedHashSet<>();
        for (Map<String, Object> fk : fks) {
            String nm = str(fk.get("name")).trim();
            if (nm.isEmpty()) {
                throw new ApiException("外键名不能为空");
            }
            if (nm.length() > 64) {
                throw new ApiException("外键名过长: " + nm);
            }
            if (!fkNames.add(nm.toLowerCase())) {
                throw new ApiException("外键名重复: " + nm);
            }
            List<String> cols = strList(fk.get("columns"));
            List<String> rcols = strList(fk.get("refColumns"));
            if (cols.isEmpty() || rcols.isEmpty()) {
                throw new ApiException("外键 " + nm + " 的字段不能为空");
            }
            if (cols.size() != rcols.size()) {
                throw new ApiException("外键 " + nm + " 的字段数量与被引用字段数量不一致");
            }
            for (String c : cols) {
                if (!names.contains(c.toLowerCase())) {
                    throw new ApiException("外键 " + nm + " 引用的字段不存在: " + c);
                }
            }
            if (str(fk.get("refSchema")).trim().isEmpty() || str(fk.get("refTable")).trim().isEmpty()) {
                throw new ApiException("外键 " + nm + " 需要指定被引用的模式和表");
            }
            validateRule(str(fk.get("onDelete")));
            validateRule(str(fk.get("onUpdate")));
            fkFirstCols.add(cols.get(0).toLowerCase());
        }
        for (Map<String, Object> ix : idxs) {
            List<Map<String, Object>> parts = castList(ix.get("columns"));
            if (!parts.isEmpty() && !bool(parts.get(0).get("expr"))) {
                fkFirstCols.add(str(parts.get(0).get("column")).trim().toLowerCase());
            }
        }
        for (Map<String, Object> col : dCols) {
            String nm = str(col.get("name")).trim();
            if (bool(col.get("autoIncrement")) && !containsIgnoreCase(pk, nm) && !fkFirstCols.contains(nm.toLowerCase())) {
                throw new ApiException("自动递增字段 " + nm + " 必须是主键或索引的一部分");
            }
        }
        // ---- validate checks ----
        if (!checks.isEmpty() && !supportsCheck(ver)) {
            throw new ApiException("当前 MySQL 版本不支持 CHECK 约束（需要 8.0.16 及以上）");
        }
        Set<String> chkNames = new LinkedHashSet<>();
        for (Map<String, Object> ck : checks) {
            String nm = str(ck.get("name")).trim();
            String expr = str(ck.get("expression")).trim();
            if (nm.isEmpty()) {
                throw new ApiException("检查约束名不能为空");
            }
            if (expr.isEmpty()) {
                throw new ApiException("检查约束 " + nm + " 的表达式不能为空");
            }
            if (!chkNames.add(nm.toLowerCase())) {
                throw new ApiException("检查约束名重复: " + nm);
            }
        }

        String q = quoteId(db) + "." + quoteId(tbl);

        // ==================== CREATE TABLE ====================
        if (current == null) {
            List<String> parts = new ArrayList<>();
            for (Map<String, Object> col : dCols) {
                parts.add(columnDesignDef(col));
            }
            if (!pk.isEmpty()) {
                parts.add("PRIMARY KEY (" + quoteIdList(pk) + ")");
            }
            for (Map<String, Object> ix : idxs) {
                parts.add(indexClause(ix, false));
            }
            for (Map<String, Object> fk : fks) {
                parts.add("CONSTRAINT " + quoteId(str(fk.get("name")).trim()) + " " + fkBody(fk));
            }
            for (Map<String, Object> ck : checks) {
                parts.add("CONSTRAINT " + quoteId(str(ck.get("name")).trim()) + " CHECK (" + str(ck.get("expression")).trim() + ")");
            }
            StringBuilder sb = new StringBuilder("CREATE TABLE ").append(q).append(" (\n  ")
                    .append(String.join(",\n  ", parts)).append("\n)");
            String oc = optionsClause(opts);
            if (!oc.isEmpty()) {
                sb.append(' ').append(oc);
            }
            List<String> out = new ArrayList<>();
            out.add(sb.toString());
            return out;
        }

        // ==================== ALTER TABLE ====================
        List<String> pre = new ArrayList<>();
        List<String> main = new ArrayList<>();

        List<Map<String, Object>> curCols = castList(current.get("columns"));
        Map<String, Map<String, Object>> curByLower = new LinkedHashMap<>();
        for (Map<String, Object> col : curCols) {
            curByLower.put(str(col.get("name")).toLowerCase(), col);
        }
        int n = dCols.size();
        List<Map<String, Object>> matched = new ArrayList<>();
        String[] finalNames = new String[n];
        String[] origNames = new String[n];
        Set<String> usedCur = new LinkedHashSet<>();
        for (int i = 0; i < n; i++) {
            Map<String, Object> col = dCols.get(i);
            String nm = str(col.get("name")).trim();
            finalNames[i] = nm;
            String on = str(col.get("origName")).trim();
            Map<String, Object> cur = null;
            if (!on.isEmpty()) {
                cur = curByLower.get(on.toLowerCase());
            }
            if (cur == null) {
                Map<String, Object> byName = curByLower.get(nm.toLowerCase());
                if (byName != null && !usedCur.contains(str(byName.get("name")).toLowerCase())) {
                    cur = byName;
                }
            }
            if (cur != null) {
                String curLower = str(cur.get("name")).toLowerCase();
                if (usedCur.contains(curLower)) {
                    cur = null;
                } else {
                    usedCur.add(curLower);
                }
            }
            matched.add(cur);
            origNames[i] = cur == null ? null : str(cur.get("name"));
        }
        List<String> removed = new ArrayList<>();
        for (Map<String, Object> col : curCols) {
            String nm = str(col.get("name"));
            if (!usedCur.contains(nm.toLowerCase())) {
                removed.add(nm);
            }
        }
        List<String> curMatched = new ArrayList<>();
        for (Map<String, Object> col : curCols) {
            String nm = str(col.get("name")).toLowerCase();
            if (usedCur.contains(nm)) {
                curMatched.add(nm);
            }
        }
        List<String> tgtMatched = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (origNames[i] != null) {
                tgtMatched.add(origNames[i].toLowerCase());
            }
        }
        boolean reorder = !curMatched.equals(tgtMatched);

        for (int i = 0; i < n; i++) {
            Map<String, Object> col = dCols.get(i);
            String nm = finalNames[i];
            String on = origNames[i];
            String def = columnDesignDef(col);
            // only place columns explicitly when the order of existing columns changed,
            // or when a new column is inserted somewhere before the last column
            String pos = (reorder || (on == null && i < n - 1)) ? (i == 0 ? " FIRST" : " AFTER " + quoteId(finalNames[i - 1])) : "";
            if (on == null) {
                main.add("ADD COLUMN " + def + pos);
            } else {
                String curDef = columnDesignDef(matched.get(i));
                boolean renamed = !on.equals(nm);
                boolean changed = !curDef.equals(def);
                if (renamed) {
                    main.add("CHANGE COLUMN " + quoteId(on) + " " + def + pos);
                } else if (changed || reorder) {
                    main.add("MODIFY COLUMN " + def + pos);
                }
            }
        }
        for (String r : removed) {
            main.add("DROP COLUMN " + quoteId(r));
        }

        // ---- primary key ----
        List<String> curPk = strList(current.get("primaryKey"));
        if (!pkEquals(curPk, pk)) {
            if (!curPk.isEmpty()) {
                main.add("DROP PRIMARY KEY");
            }
            if (!pk.isEmpty()) {
                main.add("ADD PRIMARY KEY (" + quoteIdList(pk) + ")");
            }
        }

        // ---- indexes ----
        Map<String, Map<String, Object>> curIdx = new LinkedHashMap<>();
        for (Map<String, Object> ix : castList(current.get("indexes"))) {
            curIdx.put(str(ix.get("name")), ix);
        }
        Map<String, Map<String, Object>> tgtIdx = new LinkedHashMap<>();
        for (Map<String, Object> ix : idxs) {
            tgtIdx.put(str(ix.get("name")).trim(), ix);
        }
        for (Map.Entry<String, Map<String, Object>> e : curIdx.entrySet()) {
            Map<String, Object> t = tgtIdx.get(e.getKey());
            if (t == null || !indexSig(e.getValue()).equals(indexSig(t))) {
                main.add("DROP INDEX " + quoteId(e.getKey()));
            }
        }
        for (Map.Entry<String, Map<String, Object>> e : tgtIdx.entrySet()) {
            Map<String, Object> c = curIdx.get(e.getKey());
            if (c == null || !indexSig(c).equals(indexSig(e.getValue()))) {
                main.add(indexClause(e.getValue(), true));
            }
        }

        // ---- foreign keys ----
        Map<String, Map<String, Object>> curFk = new LinkedHashMap<>();
        for (Map<String, Object> fk : castList(current.get("foreignKeys"))) {
            curFk.put(str(fk.get("name")), fk);
        }
        Map<String, Map<String, Object>> tgtFk = new LinkedHashMap<>();
        for (Map<String, Object> fk : fks) {
            tgtFk.put(str(fk.get("name")).trim(), fk);
        }
        for (Map.Entry<String, Map<String, Object>> e : curFk.entrySet()) {
            Map<String, Object> t = tgtFk.get(e.getKey());
            if (t == null) {
                main.add("DROP FOREIGN KEY " + quoteId(e.getKey()));
            } else if (!fkSig(e.getValue()).equals(fkSig(t))) {
                // same name, re-defined: drop first in a separate statement to avoid duplicate-name errors
                pre.add("ALTER TABLE " + q + " DROP FOREIGN KEY " + quoteId(e.getKey()));
            }
        }
        for (Map.Entry<String, Map<String, Object>> e : tgtFk.entrySet()) {
            Map<String, Object> c = curFk.get(e.getKey());
            if (c == null || !fkSig(c).equals(fkSig(e.getValue()))) {
                main.add("ADD CONSTRAINT " + quoteId(e.getKey()) + " " + fkBody(e.getValue()));
            }
        }

        // ---- checks ----
        Map<String, Map<String, Object>> curCk = new LinkedHashMap<>();
        for (Map<String, Object> ck : castList(current.get("checks"))) {
            curCk.put(str(ck.get("name")), ck);
        }
        Map<String, Map<String, Object>> tgtCk = new LinkedHashMap<>();
        for (Map<String, Object> ck : checks) {
            tgtCk.put(str(ck.get("name")).trim(), ck);
        }
        for (Map.Entry<String, Map<String, Object>> e : curCk.entrySet()) {
            Map<String, Object> t = tgtCk.get(e.getKey());
            if (t == null || !str(e.getValue().get("expression")).trim().equals(str(t.get("expression")).trim())) {
                // MySQL 8 allows DROP CHECK + ADD CONSTRAINT with the same name in one ALTER TABLE
                main.add("DROP CHECK " + quoteId(e.getKey()));
            }
        }
        for (Map.Entry<String, Map<String, Object>> e : tgtCk.entrySet()) {
            Map<String, Object> c = curCk.get(e.getKey());
            boolean same = c != null && str(c.get("expression")).trim().equals(str(e.getValue().get("expression")).trim());
            if (!same) {
                main.add("ADD CONSTRAINT " + quoteId(e.getKey()) + " CHECK (" + str(e.getValue().get("expression")).trim() + ")");
            }
        }

        // ---- table options ----
        Map<String, Object> curOpts = mapOf(current.get("options"));
        String tEngine = str(opts.get("engine")).trim();
        if (!tEngine.isEmpty() && !tEngine.equalsIgnoreCase(str(curOpts.get("engine")))) {
            main.add("ENGINE=" + validateIdent(tEngine, "存储引擎"));
        }
        String cCs = str(curOpts.get("charset"));
        String cColl = str(curOpts.get("collation"));
        String tCs = str(opts.get("charset")).trim();
        String tColl = str(opts.get("collation")).trim();
        boolean csChanged = !tCs.isEmpty() && !tCs.equalsIgnoreCase(cCs);
        boolean collChanged = !tColl.isEmpty() && !tColl.equalsIgnoreCase(cColl);
        if (csChanged || collChanged) {
            String useCs = !tCs.isEmpty() ? tCs : charsetOf(tColl.isEmpty() ? cColl : tColl);
            String useColl = !tColl.isEmpty() ? tColl : "";
            StringBuilder t = new StringBuilder("DEFAULT CHARSET=").append(validateIdent(useCs, "字符集"));
            if (!useColl.isEmpty()) {
                t.append(" COLLATE=").append(validateIdent(useColl, "排序规则"));
            }
            main.add(t.toString());
        }
        String tAi = str(opts.get("autoIncrement")).trim();
        if (!tAi.isEmpty() && tAi.matches("\\d{1,18}") && !tAi.equals(str(curOpts.get("autoIncrement")))) {
            main.add("AUTO_INCREMENT=" + tAi);
        }
        String cRf = str(curOpts.get("rowFormat")).toUpperCase();
        String tRf = str(opts.get("rowFormat")).trim().toUpperCase();
        if (!tRf.isEmpty() && !tRf.equals("DEFAULT") && !tRf.equals(cRf)) {
            if (!tRf.matches("DYNAMIC|FIXED|COMPRESSED|REDUNDANT|COMPACT|PAGE")) {
                throw new ApiException("行格式不合法: " + tRf);
            }
            main.add("ROW_FORMAT=" + tRf);
        }
        String cCm = str(curOpts.get("comment"));
        String tCm = str(opts.get("comment")).trim();
        if (!tCm.equals(cCm)) {
            main.add("COMMENT='" + tCm.replace("'", "''") + "'");
        }

        List<String> out = new ArrayList<>(pre);
        if (!main.isEmpty()) {
            out.add("ALTER TABLE " + q + "\n  " + String.join(",\n  ", main));
        }
        return out;
    }

    private static String quoteIdList(List<String> names) {
        List<String> q = new ArrayList<>();
        for (String n : names) {
            q.add(quoteId(n));
        }
        return String.join(", ", q);
    }


    // ==================== 数据导出 / 导入 / 数据字典 ====================

    public Map<String, Object> exportRows(String connId, String database, String table, String columnsJson,
                                          String filter, int limit) {
        ConnectionConfig c = mysqlConn(connId);
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? 10000 : limit, 100000));
        long t0 = System.currentTimeMillis();
        try (Connection conn = open(c, database)) {
            TableInfo info = tableInfo(conn, c, database, table);
            if (info.cols.isEmpty()) {
                throw new ApiException("表不存在: " + table);
            }
            List<String> picked = new ArrayList<>();
            if (columnsJson != null && !columnsJson.isBlank()) {
                try {
                    List<String> wanted = new ObjectMapper().readValue(columnsJson, new TypeReference<List<String>>() {});
                    for (String w : wanted) {
                        if (info.cols.contains(w)) {
                            picked.add(w);
                        }
                    }
                } catch (Exception ignore) {
                    // fall through to all columns
                }
            }
            if (picked.isEmpty()) {
                picked.addAll(info.cols);
            }
            StringBuilder colSql = new StringBuilder();
            for (String col : picked) {
                if (colSql.length() > 0) colSql.append(", ");
                colSql.append(quoteId(col));
            }
            String where = (filter == null || filter.isBlank()) ? "" : " WHERE " + filter.trim();
            String sql = "SELECT " + colSql + " FROM " + quoteId(database) + "." + quoteId(table) + where + " LIMIT ?";
            AuditResult ar = new AuditResult();
            List<Map<String, Object>> cols = new ArrayList<>();
            List<List<String>> rows = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, safeLimit);
                ps.setQueryTimeout(60);
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData md = rs.getMetaData();
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("label", md.getColumnLabel(i));
                        m.put("type", md.getColumnTypeName(i));
                        m.put("comment", info.comments.getOrDefault(md.getColumnLabel(i), ""));
                        cols.add(m);
                    }
                    while (rs.next()) {
                        List<String> row = new ArrayList<>();
                        for (int i = 1; i <= md.getColumnCount(); i++) {
                            row.add(rs.getString(i));
                        }
                        rows.add(row);
                    }
                }
            }
            audit("表数据-导出", c, database, renderSql(sql, List.of(safeLimit)), t0, true, rows.size(), 0, "");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("columns", cols);
            out.put("rows", rows);
            out.put("count", rows.size());
            out.put("elapsedMs", System.currentTimeMillis() - t0);
            return out;
        } catch (ApiException e) {
            audit("表数据-导出", c, database, "EXPORT " + table, t0, false, 0, 0, e.getMessage());
            throw e;
        } catch (Exception e) {
            audit("表数据-导出", c, database, "EXPORT " + table, t0, false, 0, 0, auditErr(e));
            throw dbFail("导出表数据失败", e);
        }
    }

    private static final class AuditResult {}

    @SuppressWarnings("unchecked")
    public Map<String, Object> importRows(String connId, Map<String, Object> body) {
        ConnectionConfig c = mysqlConn(connId);
        String database = str(body.get("database")).trim();
        String table = str(body.get("table")).trim();
        String mode = str(body.get("mode")).trim().toLowerCase();
        if (!List.of("insert", "skip", "replace", "upsert").contains(mode)) {
            mode = "insert";
        }
        List<String> columns = new ArrayList<>();
        if (body.get("columns") instanceof List<?> cl) {
            for (Object o : cl) {
                String col = str(o).trim();
                if (!col.isEmpty()) columns.add(col);
            }
        }
        List<List<Object>> dataRows = new ArrayList<>();
        if (body.get("rows") instanceof List<?> rl) {
            for (Object ro : rl) {
                if (ro instanceof List<?> rr) {
                    List<Object> row = new ArrayList<>();
                    for (Object v : rr) row.add(v);
                    dataRows.add(row);
                }
            }
        }
        if (columns.isEmpty()) throw new ApiException("没有可导入的字段");
        if (dataRows.isEmpty()) throw new ApiException("没有可导入的数据");
        if (dataRows.size() > 10000) throw new ApiException("单次最多导入 10000 行，请分批导入");
        long t0 = System.currentTimeMillis();
        int success = 0;
        List<String> errors = new ArrayList<>();
        try (Connection conn = open(c, database)) {
            TableInfo info = tableInfo(conn, c, database, table);
            if (info.cols.isEmpty()) throw new ApiException("目标表不存在: " + table);
            List<String> cols = new ArrayList<>();
            for (String col : columns) {
                if (info.cols.contains(col)) cols.add(col);
            }
            if (cols.isEmpty()) throw new ApiException("字段均不存在于目标表");
            String sql;
            if ("skip".equals(mode)) {
                sql = "INSERT IGNORE INTO " + quoteId(database) + "." + quoteId(table) + " (" + quoteIdList(cols) + ") VALUES (" + placeholders(cols.size()) + ")";
            } else if ("replace".equals(mode)) {
                sql = "REPLACE INTO " + quoteId(database) + "." + quoteId(table) + " (" + quoteIdList(cols) + ") VALUES (" + placeholders(cols.size()) + ")";
            } else {
                sql = "INSERT INTO " + quoteId(database) + "." + quoteId(table) + " (" + quoteIdList(cols) + ") VALUES (" + placeholders(cols.size()) + ")";
                if ("upsert".equals(mode)) {
                    StringBuilder sb = new StringBuilder(sql);
                    sb.append(" ON DUPLICATE KEY UPDATE ");
                    for (int i = 0; i < cols.size(); i++) {
                        if (i > 0) sb.append(", ");
                        sb.append(quoteId(cols.get(i))).append(" = VALUES(").append(quoteId(cols.get(i))).append(")");
                    }
                    sql = sb.toString();
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int r = 0; r < dataRows.size(); r++) {
                    List<Object> row = dataRows.get(r);
                    try {
                        for (int i = 0; i < cols.size(); i++) {
                            Object v = i < row.size() ? row.get(i) : null;
                            if (v != null && v instanceof String sv && "NULL".equalsIgnoreCase(sv.trim())) {
                                v = null;
                            }
                            ps.setObject(i + 1, v);
                        }
                        ps.executeUpdate();
                        success++;
                    } catch (Exception rowErr) {
                        errors.add("第 " + (r + 1) + " 行: " + auditErr(rowErr));
                        if (errors.size() >= 50) break;
                    }
                }
            }
            audit("表数据-导入", c, database, "IMPORT " + table + " (" + success + " rows, mode=" + mode + ")", t0, errors.isEmpty(), success, success, errors.isEmpty() ? "" : errors.get(0));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", errors.isEmpty());
            out.put("success", success);
            out.put("failed", dataRows.size() - success);
            out.put("errors", errors);
            out.put("elapsedMs", System.currentTimeMillis() - t0);
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("导入表数据失败", e);
        }
    }

    private static String placeholders(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(", ");
            sb.append('?');
        }
        return sb.toString();
    }

    public Map<String, Object> dataDictionary(String connId, String database, String table) {
        ConnectionConfig c = mysqlConn(connId);
        try (Connection conn = open(c, database)) {
            List<Map<String, Object>> tables = new ArrayList<>();
            String tSql = "SELECT table_name, table_comment, engine, table_collation, table_rows FROM information_schema.tables WHERE table_schema = ?";
            if (table != null && !table.isBlank()) tSql += " AND table_name = ?";
            tSql += " ORDER BY table_name";
            try (PreparedStatement ps = conn.prepareStatement(tSql)) {
                ps.setString(1, database);
                if (table != null && !table.isBlank()) ps.setString(2, table);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> t = new LinkedHashMap<>();
                        t.put("name", rs.getString(1));
                        t.put("comment", rs.getString(2) == null ? "" : rs.getString(2));
                        t.put("engine", rs.getString(3));
                        t.put("collation", rs.getString(4));
                        t.put("rows", rs.getLong(5));
                        tables.add(t);
                    }
                }
            }
            List<Map<String, Object>> cols = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT table_name, column_name, column_type, is_nullable, column_default, column_key, extra, column_comment FROM information_schema.columns WHERE table_schema = ? ORDER BY table_name, ordinal_position")) {
                ps.setString(1, database);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (table != null && !table.isBlank() && !table.equals(rs.getString(1))) continue;
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("table", rs.getString(1));
                        m.put("name", rs.getString(2));
                        m.put("type", rs.getString(3));
                        m.put("nullable", rs.getString(4));
                        m.put("default", rs.getString(5));
                        m.put("key", rs.getString(6));
                        m.put("extra", rs.getString(7));
                        m.put("comment", rs.getString(8) == null ? "" : rs.getString(8));
                        cols.add(m);
                    }
                }
            }
            List<Map<String, Object>> idxs = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT table_name, index_name, non_unique, GROUP_CONCAT(column_name ORDER BY seq_in_index) cols FROM information_schema.statistics WHERE table_schema = ? GROUP BY table_name, index_name, non_unique ORDER BY table_name, index_name")) {
                ps.setString(1, database);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (table != null && !table.isBlank() && !table.equals(rs.getString(1))) continue;
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("table", rs.getString(1));
                        m.put("name", rs.getString(2));
                        m.put("unique", rs.getInt(3) == 0);
                        m.put("columns", rs.getString(4));
                        idxs.add(m);
                    }
                }
            }
            StringBuilder md = new StringBuilder();
            md.append("# ").append(database).append(" 数据字典\n\n");
            if (table != null && !table.isBlank()) md.append("> 表：").append(table).append("\n\n");
            for (Map<String, Object> t : tables) {
                String tn = str(t.get("name"));
                md.append("## ").append(tn);
                if (!str(t.get("comment")).isBlank()) md.append(" — ").append(t.get("comment"));
                md.append("\n\n");
                md.append("- 引擎：").append(str(t.get("engine"))).append(" · 排序规则：").append(str(t.get("collation"))).append(" · 估算行数：").append(t.get("rows")).append("\n\n");
                md.append("| 字段 | 类型 | NULL | 默认值 | 键 | 额外 | 注释 |\n| --- | --- | --- | --- | --- | --- | --- |\n");
                for (Map<String, Object> col : cols) {
                    if (!tn.equals(str(col.get("table")))) continue;
                    md.append("| `").append(col.get("name")).append("` | ").append(col.get("type")).append(" | ")
                            .append("YES".equals(str(col.get("nullable"))) ? "✓" : "") .append(" | ")
                            .append(col.get("default") == null ? "" : String.valueOf(col.get("default")).replace("|", "\\|")).append(" | ")
                            .append(str(col.get("key"))).append(" | ").append(str(col.get("extra"))).append(" | ")
                            .append(str(col.get("comment")).replace("|", "\\|")).append(" |\n");
                }
                md.append("\n");
                List<Map<String, Object>> tIdx = new ArrayList<>();
                for (Map<String, Object> ix : idxs) if (tn.equals(str(ix.get("table")))) tIdx.add(ix);
                if (!tIdx.isEmpty()) {
                    md.append("索引：");
                    for (Map<String, Object> ix : tIdx) {
                        md.append(" `").append(ix.get("name")).append("`(").append(ix.get("columns")).append(")").append(Boolean.TRUE.equals(ix.get("unique")) ? " UNIQUE" : "").append("；");
                    }
                    md.append("\n\n");
                }
            }
            String markdown = md.toString();
            StringBuilder html = new StringBuilder();
            html.append("<!doctype html><html><head><meta charset=\"utf-8\"><title>").append(escHtml(database)).append(" 数据字典</title><style>body{font-family:-apple-system,Segoe UI,Arial,sans-serif;margin:30px;color:#1f2937}h1{font-size:24px}h2{margin-top:26px;border-bottom:1px solid #e5e7eb;padding-bottom:6px}table{border-collapse:collapse;width:100%;margin:10px 0 20px}th,td{border:1px solid #e5e7eb;padding:6px 9px;font-size:12.5px;text-align:left}th{background:#f8fafc}code{background:#f3f4f6;padding:1px 4px;border-radius:4px}.muted{color:#6b7280}</style></head><body>");
            html.append("<h1>").append(escHtml(database)).append(" 数据字典</h1>");
            for (Map<String, Object> t : tables) {
                String tn = str(t.get("name"));
                html.append("<h2>").append(escHtml(tn));
                if (!str(t.get("comment")).isBlank()) html.append(" <span class=\"muted\">— ").append(escHtml(str(t.get("comment")))).append("</span>");
                html.append("</h2><div class=\"muted\">引擎：").append(escHtml(str(t.get("engine")))).append(" · 排序规则：").append(escHtml(str(t.get("collation")))).append(" · 估算行数：").append(t.get("rows")).append("</div>");
                html.append("<table><thead><tr><th>字段</th><th>类型</th><th>NULL</th><th>默认值</th><th>键</th><th>额外</th><th>注释</th></tr></thead><tbody>");
                for (Map<String, Object> col : cols) {
                    if (!tn.equals(str(col.get("table")))) continue;
                    html.append("<tr><td><code>").append(escHtml(str(col.get("name")))).append("</code></td><td>").append(escHtml(str(col.get("type"))))
                            .append("</td><td>").append("YES".equals(str(col.get("nullable"))) ? "✓" : "")
                            .append("</td><td>").append(escHtml(col.get("default") == null ? "" : String.valueOf(col.get("default"))))
                            .append("</td><td>").append(escHtml(str(col.get("key")))).append("</td><td>").append(escHtml(str(col.get("extra"))))
                            .append("</td><td>").append(escHtml(str(col.get("comment")))).append("</td></tr>");
                }
                html.append("</tbody></table>");
            }
            html.append("</body></html>");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("database", database);
            out.put("tableCount", tables.size());
            out.put("markdown", markdown);
            out.put("html", html.toString());
            out.put("filename", database + (table != null && !table.isBlank() ? "." + table : "") + "-数据字典");
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("生成数据字典失败", e);
        }
    }

    private static String escHtml(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    // ==================== 服务器会话 / 状态 / 变量 ====================

    public List<Map<String, Object>> processList(String connId) {
        ConnectionConfig c = mysqlConn(connId);
        try (Connection conn = open(c, ""); Statement st = conn.createStatement()) {
            List<Map<String, Object>> out = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("SHOW FULL PROCESSLIST")) {
                ResultSetMetaData md = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        row.put(md.getColumnLabel(i), rs.getObject(i));
                    }
                    out.add(row);
                }
            }
            return out;
        } catch (Exception e) {
            throw dbFail("查看会话列表失败", e);
        }
    }

    public Map<String, Object> serverInfo(String connId) {
        ConnectionConfig c = mysqlConn(connId);
        try (Connection conn = open(c, ""); Statement st = conn.createStatement()) {
            List<Map<String, Object>> sessions = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("SHOW FULL PROCESSLIST")) {
                ResultSetMetaData md = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= md.getColumnCount(); i++) row.put(md.getColumnLabel(i), rs.getObject(i));
                    sessions.add(row);
                }
            }
            List<Map<String, Object>> status = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("SHOW GLOBAL STATUS")) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", rs.getString(1));
                    m.put("value", rs.getString(2));
                    status.add(m);
                }
            }
            List<Map<String, Object>> vars = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("SHOW GLOBAL VARIABLES")) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", rs.getString(1));
                    m.put("value", rs.getString(2));
                    vars.add(m);
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("processes", sessions);
            out.put("status", status);
            out.put("variables", vars);
            return out;
        } catch (Exception e) {
            throw dbFail("读取服务器状态失败", e);
        }
    }

    public Map<String, Object> killProcess(String connId, long processId) {
        ConnectionConfig c = mysqlConn(connId);
        try (Connection conn = open(c, ""); Statement st = conn.createStatement()) {
            st.execute("KILL " + processId);
            audit("服务器-结束会话", c, "", "KILL " + processId, System.currentTimeMillis(), true, 0, 0, "");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            return out;
        } catch (Exception e) {
            throw dbFail("结束会话失败", e);
        }
    }

    // ==================== 对象（视图 / 存储过程 / 函数 / 触发器 / 事件） ====================

    public List<Map<String, Object>> objectList(String connId, String database, String kind) {
        ConnectionConfig c = mysqlConn(connId);
        String k = kind == null ? "" : kind.toLowerCase();
        try (Connection conn = open(c, database)) {
            List<Map<String, Object>> out = new ArrayList<>();
            String sql;
            switch (k) {
                case "views" -> sql = "SELECT table_name name, definer, security_type, is_updatable, view_definition definition FROM information_schema.views WHERE table_schema = ? ORDER BY table_name";
                case "procedures" -> sql = "SELECT routine_name name, definer, created, last_altered, routine_comment comment FROM information_schema.routines WHERE routine_schema = ? AND routine_type = 'PROCEDURE' ORDER BY routine_name";
                case "functions" -> sql = "SELECT routine_name name, definer, created, last_altered, routine_comment comment FROM information_schema.routines WHERE routine_schema = ? AND routine_type = 'FUNCTION' ORDER BY routine_name";
                case "triggers" -> sql = "SELECT trigger_name name, event_object_table table_name, event_manipulation event, action_timing timing, action_statement definition FROM information_schema.triggers WHERE trigger_schema = ? ORDER BY trigger_name";
                case "events" -> sql = "SELECT event_name name, definer, status, event_type, interval_value, interval_field, last_executed, event_definition definition FROM information_schema.events WHERE event_schema = ? ORDER BY event_name";
                default -> throw new ApiException("不支持的对象类型: " + kind);
            }
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, database);
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData md = rs.getMetaData();
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (int i = 1; i <= md.getColumnCount(); i++) {
                            Object v = rs.getObject(i);
                            if (v instanceof java.sql.Timestamp ts) v = ts.toString();
                            row.put(md.getColumnLabel(i), v == null ? "" : v);
                        }
                        out.add(row);
                    }
                }
            }
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("读取对象列表失败", e);
        }
    }

    public Map<String, Object> objectDdl(String connId, String database, String kind, String name) {
        ConnectionConfig c = mysqlConn(connId);
        String k = kind == null ? "" : kind.toLowerCase();
        String cmd;
        switch (k) {
            case "views", "view" -> cmd = "SHOW CREATE VIEW ";
            case "procedures", "procedure" -> cmd = "SHOW CREATE PROCEDURE ";
            case "functions", "function" -> cmd = "SHOW CREATE FUNCTION ";
            case "triggers", "trigger" -> cmd = "SHOW CREATE TRIGGER ";
            case "events", "event" -> cmd = "SHOW CREATE EVENT ";
            case "tables", "table" -> cmd = "SHOW CREATE TABLE ";
            default -> throw new ApiException("不支持的对象类型: " + kind);
        }
        try (Connection conn = open(c, database); Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(cmd + quoteId(database) + "." + quoteId(name))) {
            Map<String, Object> out = new LinkedHashMap<>();
            if (rs.next()) {
                out.put("name", name);
                out.put("kind", k);
                out.put("ddl", rs.getString(2));
                out.put("createSql", rs.getString(2));
            } else {
                throw new ApiException("对象定义不存在: " + name);
            }
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("读取对象定义失败", e);
        }
    }

    // ==================== SQL 文件恢复向导 ====================

    public Map<String, Object> restoreScript(String connId, String database, String sql, boolean stopOnError) {
        ConnectionConfig c = mysqlConn(connId);
        List<String> stmts = splitSqlStatements(sql == null ? "" : sql);
        List<Map<String, Object>> results = new ArrayList<>();
        long totalStart = System.currentTimeMillis();
        int okCount = 0;
        int failCount = 0;
        try (Connection conn = open(c, database, true)) {
            for (int i = 0; i < stmts.size(); i++) {
                String st = stmts.get(i);
                if (st == null || st.isBlank()) continue;
                long t0 = System.currentTimeMillis();
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("index", i + 1);
                r.put("sql", st.length() > 300 ? st.substring(0, 300) + "…" : st);
                try (Statement stat = conn.createStatement()) {
                    boolean has = stat.execute(st);
                    r.put("ok", true);
                    r.put("rows", has ? 0 : Math.max(0, stat.getUpdateCount()));
                    okCount++;
                } catch (Exception e) {
                    failCount++;
                    r.put("ok", false);
                    r.put("error", auditErr(e));
                    results.add(r);
                    if (stopOnError) {
                        break;
                    }
                    continue;
                }
                r.put("elapsedMs", System.currentTimeMillis() - t0);
                results.add(r);
            }
        } catch (Exception e) {
            throw dbFail("执行 SQL 失败", e);
        }
        audit("SQL文件恢复", c, database, "RESTORE " + stmts.size() + " statements", totalStart, failCount == 0, okCount, okCount, failCount > 0 ? failCount + " statements failed" : "");
        if (failCount == 0) clearTableInfoCache(connId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", failCount == 0);
        out.put("total", stmts.size());
        out.put("success", okCount);
        out.put("failed", failCount);
        out.put("results", results);
        out.put("elapsedMs", System.currentTimeMillis() - totalStart);
        return out;
    }

    // ==================== 结构 / 数据对比同步 ====================

    public Map<String, Object> schemaCompare(String sourceConnId, String sourceDb, String targetConnId, String targetDb) {
        ConnectionConfig sc = mysqlConn(sourceConnId);
        ConnectionConfig tc = mysqlConn(targetConnId);
        List<String> statements = new ArrayList<>();
        List<Map<String, Object>> details = new ArrayList<>();
        try (Connection sconn = open(sc, sourceDb); Connection tconn = open(tc, targetDb)) {
            Map<String, String> srcTables = tableNames(sconn, sourceDb);
            Map<String, String> tgtTables = tableNames(tconn, targetDb);
            Map<String, Map<String, String>> allSrcCols = bulkColumnDefs(sconn, sourceDb);
            Map<String, Map<String, String>> allTgtCols = bulkColumnDefs(tconn, targetDb);
            Map<String, Map<String, String>> allSrcIdx = bulkIndexDefs(sconn, sourceDb);
            Map<String, Map<String, String>> allTgtIdx = bulkIndexDefs(tconn, targetDb);
            for (Map.Entry<String, String> e : srcTables.entrySet()) {
                String t = e.getKey();
                if (!tgtTables.containsKey(t)) {
                    String create = showCreate(sconn, "TABLE", sourceDb, t);
                    if (create != null && !create.isBlank()) {
                        statements.add(create.endsWith(";") ? create : create + ";");
                        Map<String, Object> d = new LinkedHashMap<>();
                        d.put("table", t); d.put("action", "CREATE TABLE"); d.put("summary", "目标库缺少表，将创建");
                        details.add(d);
                    }
                    continue;
                }
                Map<String, String> scol = allSrcCols.getOrDefault(t, new LinkedHashMap<>());
                Map<String, String> tcol = allTgtCols.getOrDefault(t, new LinkedHashMap<>());
                List<String> alters = new ArrayList<>();
                for (Map.Entry<String, String> ce : scol.entrySet()) {
                    if (!tcol.containsKey(ce.getKey())) {
                        alters.add("ADD COLUMN `" + ce.getKey().replace("`", "``") + "` " + ce.getValue());
                    } else if (!ce.getValue().equals(tcol.get(ce.getKey()))) {
                        alters.add("MODIFY COLUMN `" + ce.getKey().replace("`", "``") + "` " + ce.getValue());
                    }
                }
                for (String cn : tcol.keySet()) {
                    if (!scol.containsKey(cn)) alters.add("DROP COLUMN `" + cn.replace("`", "``") + "`");
                }
                Map<String, String> six = allSrcIdx.getOrDefault(t, new LinkedHashMap<>());
                Map<String, String> tix = allTgtIdx.getOrDefault(t, new LinkedHashMap<>());
                for (Map.Entry<String, String> ie : six.entrySet()) {
                    if (!tix.containsKey(ie.getKey())) {
                        String v = ie.getValue();
                        if (v.startsWith("PRIMARY")) {
                            alters.add("ADD PRIMARY KEY (" + v.substring(v.indexOf('(')));
                        } else {
                            boolean unique = v.startsWith("UNIQUE ");
                            String body = unique ? v.substring("UNIQUE ".length()) : v;
                            alters.add("ADD " + (unique ? "UNIQUE " : "") + "INDEX `" + ie.getKey().replace("`", "``") + "` " + body.substring(body.indexOf('(')));
                        }
                    }
                }
                for (String ix : tix.keySet()) {
                    if (!six.containsKey(ix)) {
                        alters.add(("PRIMARY".equals(ix) ? "DROP PRIMARY KEY" : "DROP INDEX `" + ix.replace("`", "``") + "`"));
                    }
                }
                if (!alters.isEmpty()) {
                    String safeTable = t.replace("`", "``");
                    statements.add("ALTER TABLE `" + safeTable + "`\n  " + String.join(",\n  ", alters) + ";");
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("table", t); d.put("action", "ALTER TABLE"); d.put("summary", String.join("; ", alters));
                    details.add(d);
                }
            }
            for (String t : tgtTables.keySet()) {
                if (!srcTables.containsKey(t)) {
                    statements.add("DROP TABLE `" + t.replace("`", "``") + "`;");
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("table", t); d.put("action", "DROP TABLE"); d.put("summary", "目标库多出的表，将删除");
                    details.add(d);
                }
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("结构对比失败", e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sourceDatabase", sourceDb);
        out.put("targetDatabase", targetDb);
        out.put("statements", statements);
        out.put("details", details);
        out.put("count", statements.size());
        return out;
    }

    private Map<String, String> tableNames(Connection conn, String db) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT table_name, table_comment FROM information_schema.tables WHERE table_schema = ? AND table_type = 'BASE TABLE' ORDER BY table_name")) {
            ps.setString(1, db);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.put(rs.getString(1), rs.getString(2) == null ? "" : rs.getString(2));
            }
        }
        return out;
    }

    private String showCreate(Connection conn, String type, String db, String table) throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SHOW CREATE " + type + " " + quoteId(db) + "." + quoteId(table))) {
            if (rs.next()) return rs.getString(2);
        }
        return null;
    }

    private Map<String, Map<String, String>> bulkColumnDefs(Connection conn, String db) throws Exception {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT table_name, column_name, column_type, is_nullable, column_default, extra, column_comment, character_set_name, collation_name FROM information_schema.columns WHERE table_schema = ? ORDER BY table_name, ordinal_position")) {
            ps.setString(1, db);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String table = rs.getString(1);
                    String name = rs.getString(2);
                    StringBuilder d = new StringBuilder(rs.getString(3));
                    if (rs.getString(8) != null && !rs.getString(8).isEmpty()) d.append(" CHARACTER SET ").append(rs.getString(8));
                    if (rs.getString(9) != null && !rs.getString(9).isEmpty()) d.append(" COLLATE ").append(rs.getString(9));
                    d.append("YES".equalsIgnoreCase(rs.getString(4)) ? " NULL" : " NOT NULL");
                    String def = rs.getString(5);
                    if (def != null) d.append(" DEFAULT '").append(def.replace("'", "''")).append("'");
                    String extra = rs.getString(6);
                    if (extra != null && !extra.isBlank()) d.append(" ").append(extra);
                    String comment = rs.getString(7);
                    if (comment != null && !comment.isEmpty()) d.append(" COMMENT '").append(comment.replace("'", "''")).append("'");
                    out.computeIfAbsent(table, k -> new LinkedHashMap<>()).put(name, d.toString());
                }
            }
        }
        return out;
    }

    private Map<String, Map<String, String>> bulkIndexDefs(Connection conn, String db) throws Exception {
        Map<String, Map<String, List<String>>> cols = new LinkedHashMap<>();
        Map<String, Map<String, Boolean>> uniq = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT table_name, index_name, non_unique, column_name FROM information_schema.statistics WHERE table_schema = ? ORDER BY table_name, index_name, seq_in_index")) {
            ps.setString(1, db);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String table = rs.getString(1);
                    String name = rs.getString(2);
                    uniq.computeIfAbsent(table, k -> new LinkedHashMap<>()).putIfAbsent(name, rs.getInt(3) == 0);
                    cols.computeIfAbsent(table, k -> new LinkedHashMap<>()).computeIfAbsent(name, k -> new ArrayList<>()).add("`" + rs.getString(4).replace("`", "``") + "`");
                }
            }
        }
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, List<String>>> te : cols.entrySet()) {
            Map<String, String> m = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> e : te.getValue().entrySet()) {
                String list = "(" + String.join(", ", e.getValue()) + ")";
                String v = "PRIMARY".equals(e.getKey()) ? "PRIMARY " + list : (uniq.getOrDefault(te.getKey(), new LinkedHashMap<>()).getOrDefault(e.getKey(), false) ? "UNIQUE " : "") + "INDEX " + list;
                m.put(e.getKey(), v);
            }
            out.put(te.getKey(), m);
        }
        return out;
    }

    private Map<String, String> columnDefs(Connection conn, String db, String table) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT column_name, column_type, is_nullable, column_default, extra, column_comment, character_set_name, collation_name FROM information_schema.columns WHERE table_schema = ? AND table_name = ? ORDER BY ordinal_position")) {
            ps.setString(1, db);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    StringBuilder d = new StringBuilder(rs.getString(2));
                    if (rs.getString(7) != null && !rs.getString(7).isEmpty()) d.append(" CHARACTER SET ").append(rs.getString(7));
                    if (rs.getString(8) != null && !rs.getString(8).isEmpty()) d.append(" COLLATE ").append(rs.getString(8));
                    d.append("NULL".equalsIgnoreCase(rs.getString(3)) ? " NULL" : " NOT NULL");
                    String def = rs.getString(4);
                    if (def != null) d.append(" DEFAULT '").append(def.replace("'", "''")).append("'");
                    String extra = rs.getString(5);
                    if (extra != null && !extra.isBlank()) d.append(" ").append(extra);
                    String comment = rs.getString(6);
                    if (comment != null && !comment.isEmpty()) d.append(" COMMENT '").append(comment.replace("'", "''")).append("'");
                    out.put(name, d.toString());
                }
            }
        }
        return out;
    }

    private Map<String, String> indexDefs(Connection conn, String db, String table) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        Map<String, List<String>> cols = new LinkedHashMap<>();
        Map<String, Boolean> uniq = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT index_name, non_unique, column_name FROM information_schema.statistics WHERE table_schema = ? AND table_name = ? ORDER BY index_name, seq_in_index")) {
            ps.setString(1, db);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    uniq.putIfAbsent(name, rs.getInt(2) == 0);
                    cols.computeIfAbsent(name, k -> new ArrayList<>()).add("`" + rs.getString(3).replace("`", "``") + "`");
                }
            }
        }
        for (Map.Entry<String, List<String>> e : cols.entrySet()) {
            String list = "(" + String.join(", ", e.getValue()) + ")";
            String v = "PRIMARY".equals(e.getKey()) ? "PRIMARY " + list : (uniq.getOrDefault(e.getKey(), false) ? "UNIQUE " : "") + "INDEX " + list;
            out.put(e.getKey(), v);
        }
        return out;
    }

    public Map<String, Object> dataCompare(String sourceConnId, String sourceDb, String sourceTable,
                                           String targetConnId, String targetDb, String targetTable) {
        ConnectionConfig sc = mysqlConn(sourceConnId);
        ConnectionConfig tc = mysqlConn(targetConnId);
        List<String> statements = new ArrayList<>();
        int added = 0, updated = 0, deleted = 0, same = 0;
        try (Connection sconn = open(sc, sourceDb); Connection tconn = open(tc, targetDb)) {
            List<String> pks = primaryKeys(sconn, sourceDb, sourceTable);
            List<String> cols = new ArrayList<>();
            Map<String, String> stype = new LinkedHashMap<>();
            try (PreparedStatement ps = sconn.prepareStatement("SELECT column_name, data_type FROM information_schema.columns WHERE table_schema = ? AND table_name = ? ORDER BY ordinal_position")) {
                ps.setString(1, sourceDb);
                ps.setString(2, sourceTable);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) { cols.add(rs.getString(1)); stype.put(rs.getString(1), rs.getString(2)); }
                }
            }
            if (cols.isEmpty()) throw new ApiException("源表不存在或没有字段: " + sourceTable);
            if (pks.isEmpty()) pks.addAll(cols);
            String select = "SELECT " + quoteIdList(cols) + " FROM " + quoteId(sourceDb) + "." + quoteId(sourceTable) + " LIMIT 5000";
            Map<String, Map<String, Object>> src = new LinkedHashMap<>();
            try (Statement st = sconn.createStatement(); ResultSet rs = st.executeQuery(select)) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (String col : cols) row.put(col, rs.getString(col));
                    src.put(pkKey(row, pks), row);
                }
            }
            Map<String, Map<String, Object>> dst = new LinkedHashMap<>();
            String tselect = "SELECT " + quoteIdList(cols) + " FROM " + quoteId(targetDb) + "." + quoteId(targetTable) + " LIMIT 5000";
            try (Statement st = tconn.createStatement(); ResultSet rs = st.executeQuery(tselect)) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (String col : cols) row.put(col, rs.getString(col));
                    dst.put(pkKey(row, pks), row);
                }
            } catch (Exception e) {
                // target table may not exist; all rows become inserts
            }
            String qtable = quoteId(targetDb) + "." + quoteId(targetTable);
            for (Map.Entry<String, Map<String, Object>> e : src.entrySet()) {
                Map<String, Object> srow = e.getValue();
                Map<String, Object> drow = dst.get(e.getKey());
                if (drow == null) {
                    StringBuilder sb = new StringBuilder("INSERT INTO ").append(qtable).append(" (").append(quoteIdList(cols)).append(") VALUES (");
                    for (int i = 0; i < cols.size(); i++) {
                        if (i > 0) sb.append(", ");
                        sb.append(sqlLiteral(srow.get(cols.get(i)), stype.get(cols.get(i))));
                    }
                    sb.append(");");
                    statements.add(sb.toString());
                    added++;
                } else if (!rowsEqual(srow, drow, cols)) {
                    StringBuilder sb = new StringBuilder("UPDATE ").append(qtable).append(" SET ");
                    boolean first = true;
                    for (String col : cols) {
                        if (pks.contains(col)) continue;
                        if (!first) sb.append(", ");
                        first = false;
                        sb.append(quoteId(col)).append(" = ").append(sqlLiteral(srow.get(col), stype.get(col)));
                    }
                    if (first) continue;
                    sb.append(" WHERE ").append(pkWhere(srow, pks, stype)).append(";");
                    statements.add(sb.toString());
                    updated++;
                } else same++;
            }
            for (Map.Entry<String, Map<String, Object>> e : dst.entrySet()) {
                if (!src.containsKey(e.getKey())) {
                    statements.add("DELETE FROM " + qtable + " WHERE " + pkWhere(e.getValue(), pks, stype) + ";");
                    deleted++;
                }
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("数据对比失败", e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sourceTable", sourceTable);
        out.put("targetTable", targetTable);
        out.put("statements", statements);
        out.put("added", added);
        out.put("updated", updated);
        out.put("deleted", deleted);
        out.put("same", same);
        out.put("count", statements.size());
        return out;
    }

    private List<String> primaryKeys(Connection conn, String db, String table) throws Exception {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT column_name FROM information_schema.key_column_usage WHERE table_schema = ? AND table_name = ? AND constraint_name = 'PRIMARY' ORDER BY ordinal_position")) {
            ps.setString(1, db);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(rs.getString(1));
            }
        }
        return out;
    }

    private static String pkKey(Map<String, Object> row, List<String> pks) {
        StringBuilder sb = new StringBuilder();
        for (String pk : pks) {
            Object v = row.get(pk);
            sb.append(v == null ? "\u0000NULL" : String.valueOf(v)).append('\u0001');
        }
        return sb.toString();
    }

    private static boolean rowsEqual(Map<String, Object> a, Map<String, Object> b, List<String> cols) {
        for (String col : cols) {
            String x = a.get(col) == null ? null : String.valueOf(a.get(col));
            String y = b.get(col) == null ? null : String.valueOf(b.get(col));
            if (!java.util.Objects.equals(x, y)) return false;
        }
        return true;
    }

    private static String sqlLiteral(Object v, String type) {
        if (v == null) return "NULL";
        String s = String.valueOf(v);
        String t = type == null ? "" : type.toLowerCase();
        if (List.of("tinyint", "smallint", "mediumint", "int", "integer", "bigint", "decimal", "numeric", "float", "double", "real", "bit").contains(t) && s.matches("-?\\d+(\\.\\d+)?")) {
            return s;
        }
        return "'" + s.replace("\\", "\\\\").replace("'", "''").replace("\n", "\\n").replace("\r", "\\r") + "'";
    }

    private static String pkWhere(Map<String, Object> row, List<String> pks, Map<String, String> types) {
        List<String> parts = new ArrayList<>();
        for (String pk : pks) {
            Object v = row.get(pk);
            if (v == null) parts.add(quoteId(pk) + " IS NULL");
            else parts.add(quoteId(pk) + " = " + sqlLiteral(v, types.get(pk)));
        }
        return String.join(" AND ", parts);
    }

    public List<Map<String, Object>> applyStatements(String connId, String database, List<String> statements, boolean stopOnError) {
        ConnectionConfig c = mysqlConn(connId);
        List<Map<String, Object>> results = new ArrayList<>();
        long t0 = System.currentTimeMillis();
        try (Connection conn = open(c, database, true)) {
            int idx = 0;
            for (String sql : statements) {
                idx++;
                if (sql == null || sql.isBlank()) continue;
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("index", idx);
                r.put("sql", sql);
                try (Statement st = conn.createStatement()) {
                    st.execute(sql);
                    r.put("ok", true);
                } catch (Exception e) {
                    r.put("ok", false);
                    r.put("error", auditErr(e));
                    results.add(r);
                    if (stopOnError) break;
                    continue;
                }
                results.add(r);
            }
            clearTableInfoCache(connId);
            audit("同步执行", c, database, "SYNC " + statements.size() + " statements", t0, true, 0, results.size(), "");
            return results;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("执行同步 SQL 失败", e);
        }
    }

    // ==================== 用户 / 权限 ====================

    public List<Map<String, Object>> listUsers(String connId) {
        ConnectionConfig c = mysqlConn(connId);
        try (Connection conn = open(c, ""); Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT user, host FROM mysql.user ORDER BY user, host")) {
            List<Map<String, Object>> out = new ArrayList<>();
            while (rs.next()) {
                String u = rs.getString(1);
                String h = rs.getString(2);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("user", u);
                row.put("host", h);
                List<String> grants = new ArrayList<>();
                try (Statement gs = conn.createStatement(); ResultSet gr = gs.executeQuery("SHOW GRANTS FOR '" + u.replace("'", "''") + "'@'" + h.replace("'", "''") + "'")) {
                    while (gr.next()) grants.add(gr.getString(1));
                } catch (Exception ignore) { /* ignore individual grant errors */ }
                row.put("grants", grants);
                out.add(row);
            }
            return out;
        } catch (Exception e) {
            throw dbFail("读取用户列表失败", e);
        }
    }

    public Map<String, Object> createUser(String connId, Map<String, Object> body) {
        String user = str(body.get("user")).trim();
        String host = str(body.get("host")).trim();
        String password = str(body.get("password"));
        if (host.isEmpty()) host = "%";
        if (user.isEmpty()) throw new ApiException("用户名不能为空");
        String sql = "CREATE USER '" + user.replace("'", "''") + "'@'" + host.replace("'", "''") + "' IDENTIFIED BY '" + password.replace("'", "''") + "'";
        return executeDdl(connId, "", sql, "创建用户");
    }

    public Map<String, Object> userPrivilege(String connId, Map<String, Object> body) {
        String action = str(body.get("action")).trim();
        String user = str(body.get("user")).trim();
        String host = str(body.get("host")).trim();
        String db = str(body.get("database")).trim();
        String privileges = str(body.get("privileges")).trim();
        if (host.isEmpty()) host = "%";
        String who = "'" + user.replace("'", "''") + "'@'" + host.replace("'", "''") + "'";
        String sql;
        if ("drop".equalsIgnoreCase(action)) {
            sql = "DROP USER " + who;
        } else if ("grant".equalsIgnoreCase(action)) {
            if (!privileges.matches("[A-Za-z0-9_,\\s*]+")) throw new ApiException("权限格式不合法");
            String scope = db.isEmpty() ? "*.*" : "`" + db.replace("`", "``") + "`.*";
            sql = "GRANT " + privileges.toUpperCase() + " ON " + scope + " TO " + who;
        } else if ("revoke".equalsIgnoreCase(action)) {
            if (!privileges.matches("[A-Za-z0-9_,\\s*]+")) throw new ApiException("权限格式不合法");
            String scope = db.isEmpty() ? "*.*" : "`" + db.replace("`", "``") + "`.*";
            sql = "REVOKE " + privileges.toUpperCase() + " ON " + scope + " FROM " + who;
        } else {
            throw new ApiException("不支持的操作: " + action);
        }
        if (!"drop".equalsIgnoreCase(action)) {
            // common safe path: if grant called without privileges, default common privileges
            if (privileges.isEmpty()) throw new ApiException("请填写权限，如 SELECT,INSERT,UPDATE,DELETE");
        }
        executeDdl(connId, "", sql, "用户权限");
        return Map.of("ok", true, "sql", sql);
    }

    // ==================== 数据生成 ====================

    public Map<String, Object> generateData(String connId, Map<String, Object> body) {
        ConnectionConfig c = mysqlConn(connId);
        String database = str(body.get("database")).trim();
        String table = str(body.get("table")).trim();
        int count = 0;
        try { count = Math.max(1, Math.min(1000, Integer.parseInt(str(body.get("count")).trim()))); } catch (Exception e) { count = 10; }
        Map<String, Object> overrides = body.get("overrides") instanceof Map<?, ?> om ? castMap(om) : new LinkedHashMap<>();
        long t0 = System.currentTimeMillis();
        int inserted = 0;
        try (Connection conn = open(c, database)) {
            List<Map<String, Object>> cols = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT column_name, data_type, column_type, is_nullable, column_key, extra, column_default FROM information_schema.columns WHERE table_schema = ? AND table_name = ? ORDER BY ordinal_position")) {
                ps.setString(1, database);
                ps.setString(2, table);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("name", rs.getString(1));
                        m.put("type", rs.getString(2));
                        m.put("columnType", rs.getString(3));
                        m.put("nullable", rs.getString(4));
                        m.put("key", rs.getString(5));
                        m.put("extra", rs.getString(6));
                        m.put("default", rs.getString(7));
                        cols.add(m);
                    }
                }
            }
            if (cols.isEmpty()) throw new ApiException("表不存在: " + table);
            List<Map<String, Object>> insertCols = new ArrayList<>();
            for (Map<String, Object> col : cols) {
                String extra = str(col.get("extra")).toLowerCase();
                if (extra.contains("auto_increment") || extra.contains("generated")) continue;
                insertCols.add(col);
            }
            if (insertCols.isEmpty()) throw new ApiException("没有可写入的非自增字段");
            List<String> names = new ArrayList<>();
            for (Map<String, Object> col : insertCols) names.add(str(col.get("name")));
            String sql = "INSERT INTO " + quoteId(database) + "." + quoteId(table) + " (" + quoteIdList(names) + ") VALUES (" + placeholders(names.size()) + ")";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < count; i++) {
                    for (int j = 0; j < insertCols.size(); j++) {
                        Map<String, Object> col = insertCols.get(j);
                        String cn = str(col.get("name"));
                        Object v;
                        if (overrides.containsKey(cn)) {
                            v = overrides.get(cn);
                        } else {
                            v = randomValue(str(col.get("type")), str(col.get("columnType")), cn, i);
                        }
                        ps.setObject(j + 1, v);
                    }
                    ps.executeUpdate();
                    inserted++;
                }
            }
            audit("数据生成", c, database, "GENERATE " + table + " " + inserted + " rows", t0, true, inserted, inserted, "");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("inserted", inserted);
            out.put("elapsedMs", System.currentTimeMillis() - t0);
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw dbFail("生成测试数据失败", e);
        }
    }

    private Map<String, Object> castMap(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
        return out;
    }

    private static Object randomValue(String type, String columnType, String name, int rowIndex) {
        String t = type == null ? "" : type.toLowerCase();
        String lname = name == null ? "" : name.toLowerCase();
        java.util.Random rnd = new java.util.Random();
        if (t.contains("int")) return rnd.nextInt(1000) + 1;
        if (t.contains("decimal") || t.contains("double") || t.contains("float")) return Math.round(rnd.nextDouble() * 10000) / 100.0;
        if (t.equals("date")) return new java.sql.Date(System.currentTimeMillis() - rnd.nextInt(365 * 3) * 86400000L).toString();
        if (t.contains("datetime") || t.contains("timestamp")) return new java.sql.Timestamp(System.currentTimeMillis() - rnd.nextInt(90) * 86400000L);
        if (t.equals("time")) return String.format("%02d:%02d:%02d", rnd.nextInt(24), rnd.nextInt(60), rnd.nextInt(60));
        if (t.equals("year")) return String.valueOf(2020 + rnd.nextInt(7));
        if (t.equals("json")) return "{\"demo\":" + rowIndex + "}";
        if (t.contains("enum") || t.contains("set")) {
            String[] options = parseEnumOptions(columnType);
            if (options.length > 0) return options[rnd.nextInt(options.length)];
        }
        if (t.equals("bit")) return rnd.nextBoolean() ? 1 : 0;
        if (lname.contains("email")) return "user" + rowIndex + "@example.com";
        if (lname.contains("phone") || lname.contains("mobile") || lname.contains("tel")) return "138" + String.format("%08d", rnd.nextInt(100000000));
        if (lname.contains("name")) return "测试用户" + rowIndex;
        if (lname.contains("code") || lname.contains("no")) return "T" + System.currentTimeMillis() % 100000 + rowIndex;
        if (lname.contains("address")) return "测试地址" + rowIndex + "号";
        if (t.equals("char") || t.contains("text") || t.contains("varchar")) return "示例_" + name + "_" + rowIndex;
        if (t.contains("blob") || t.contains("binary")) return new byte[]{1, 2, 3};
        return "value_" + rowIndex;
    }

    private static String[] parseEnumOptions(String columnType) {
        if (columnType == null) return new String[0];
        int l = columnType.indexOf('(');
        int r = columnType.lastIndexOf(')');
        if (l < 0 || r <= l) return new String[0];
        String inner = columnType.substring(l + 1, r);
        List<String> out = new ArrayList<>();
        for (String p : inner.split(",")) {
            String v = p.trim();
            if (v.startsWith("'") && v.endsWith("'") && v.length() >= 2) v = v.substring(1, v.length() - 1);
            out.add(v.replace("''", "'"));
        }
        return out.toArray(new String[0]);
    }

    // ==================== ER 关系图 / 外键参考 ====================

    public Map<String, Object> erDiagram(String connId, String database) {
        ConnectionConfig c = mysqlConn(connId);
        try (Connection conn = open(c, database)) {
            List<Map<String, Object>> tables = new ArrayList<>();
            Map<String, Map<String, Object>> tableMap = new LinkedHashMap<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT table_name, table_comment FROM information_schema.tables WHERE table_schema = ? AND table_type = 'BASE TABLE' ORDER BY table_name")) {
                ps.setString(1, database);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> t = new LinkedHashMap<>();
                        t.put("name", rs.getString(1));
                        t.put("comment", rs.getString(2) == null ? "" : rs.getString(2));
                        t.put("columns", new ArrayList<Map<String, Object>>());
                        tables.add(t);
                        tableMap.put(t.get("name").toString(), t);
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("SELECT table_name, column_name, column_type, column_key, column_comment FROM information_schema.columns WHERE table_schema = ? ORDER BY table_name, ordinal_position")) {
                ps.setString(1, database);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> t = tableMap.get(rs.getString(1));
                        if (t == null) continue;
                        Map<String, Object> col = new LinkedHashMap<>();
                        col.put("name", rs.getString(2));
                        col.put("type", rs.getString(3));
                        col.put("key", rs.getString(4));
                        col.put("comment", rs.getString(5) == null ? "" : rs.getString(5));
                        ((List<Map<String, Object>>) t.get("columns")).add(col);
                    }
                }
            }
            List<Map<String, Object>> edges = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT table_name, column_name, constraint_name, referenced_table_name, referenced_column_name FROM information_schema.key_column_usage WHERE table_schema = ? AND referenced_table_name IS NOT NULL ORDER BY table_name, constraint_name, ordinal_position")) {
                ps.setString(1, database);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> e = new LinkedHashMap<>();
                        e.put("from", rs.getString(1));
                        e.put("fromColumn", rs.getString(2));
                        e.put("name", rs.getString(3));
                        e.put("to", rs.getString(4));
                        e.put("toColumn", rs.getString(5));
                        edges.add(e);
                    }
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("database", database);
            out.put("tables", tables);
            out.put("edges", edges);
            return out;
        } catch (Exception e) {
            throw dbFail("生成 ER 图失败", e);
        }
    }

    public Map<String, Object> foreignKeyValues(String connId, String database, String table, String column) {
        ConnectionConfig c = mysqlConn(connId);
        try (Connection conn = open(c, database)) {
            String refTable = null;
            String refColumn = null;
            try (PreparedStatement ps = conn.prepareStatement("SELECT referenced_table_schema, referenced_table_name, referenced_column_name FROM information_schema.key_column_usage WHERE table_schema = ? AND table_name = ? AND column_name = ? AND referenced_table_name IS NOT NULL LIMIT 1")) {
                ps.setString(1, database);
                ps.setString(2, table);
                ps.setString(3, column);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        refTable = rs.getString(2);
                        refColumn = rs.getString(3);
                    }
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            if (refTable == null) {
                out.put("found", false);
                out.put("values", new ArrayList<>());
                return out;
            }
            List<String> values = new ArrayList<>();
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT DISTINCT " + quoteId(refColumn) + " FROM " + quoteId(database) + "." + quoteId(refTable) + " WHERE " + quoteId(refColumn) + " IS NOT NULL LIMIT 300")) {
                while (rs.next()) values.add(rs.getString(1));
            }
            out.put("found", true);
            out.put("refTable", refTable);
            out.put("refColumn", refColumn);
            out.put("values", values);
            return out;
        } catch (Exception e) {
            throw dbFail("读取外键参考值失败", e);
        }
    }

}
