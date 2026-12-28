package com.opstool.service;

import com.opstool.util.ApiException;
import com.opstool.util.AppPaths;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.bouncycastle.asn1.ASN1Sequence;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.springframework.stereotype.Service;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Local HTTP/HTTPS capture proxy (Fiddler/Charles style). Plain HTTP is forwarded as-is; HTTPS is decrypted by
 * dynamically minting per-host certificates signed by a local root CA stored in {@code <dataDir>/capture/ca.p12}.
 * Captured requests are kept in memory (newest first, summarised for the list, full detail on demand).
 */
@Service
public class CaptureService {

    private static final int MAX_BODY_CAPTURE = 512 * 1024;
    private static final int MAX_RECORDS = 400;
    private static final int LIST_LIMIT = 300;
    private static final char[] CA_PASS = "opstool-capture".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path dir = AppPaths.dataDir().resolve("capture");
    private final Object lock = new Object();
    private final List<Map<String, Object>> records = new ArrayList<>();
    private final AtomicLong seq = new AtomicLong(0);
    private final Map<String, SSLContext> hostContexts = new ConcurrentHashMap<>();
    private final ExecutorService workers = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "opstool-capture");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean running = false;
    private volatile int port = 9000;
    private volatile boolean systemProxyEnabled = false;
    private volatile String lastError = "";
    private volatile Boolean caTrusted = null;
    private volatile long caTrustChkAt = 0L;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private KeyPair leafKeyPair;
    private SSLContext caContext;
    private PrivateKey caKey;
    private X509Certificate caCert;
    private SSLContext upstreamContext;

    @PostConstruct
    public void init() {
        Thread t = new Thread(() -> {
            try {
                ensureCa();
                if (isWindows()) {
                    if (windowsSystemProxyActive()) {
                        systemProxyEnabled = true;
                    }
                    checkTrustCached(true);
                }
            } catch (Exception ignore) {
                // warm-up is best-effort
            }
        }, "opstool-capture-init");
        t.setDaemon(true);
        t.start();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static String osKind() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win")) return "win";
        if (os.contains("mac")) return "mac";
        return "linux";
    }

    // ==================== lifecycle ====================

    public synchronized Map<String, Object> start(Integer wantedPort) {
        int usePort = wantedPort == null || wantedPort <= 0 ? port : wantedPort;
        if (usePort < 1 || usePort > 65535) {
            throw new ApiException("端口不合法，范围 1-65535");
        }
        if (running) {
            if (usePort != port) {
                throw new ApiException("抓包已在运行（端口 " + port + "），请先停止再更换端口");
            }
            return status();
        }
        try {
            ensureCa();
        } catch (Exception e) {
            throw new ApiException("初始化抓包证书失败：" + e.getMessage());
        }
        try {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress("0.0.0.0", usePort));
            serverSocket = ss;
            port = usePort;
            running = true;
            lastError = "";
            acceptThread = new Thread(this::acceptLoop, "opstool-capture-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();
        } catch (java.net.BindException e) {
            throw new ApiException("端口 " + usePort + " 已被占用，请更换端口后重试");
        } catch (Exception e) {
            throw new ApiException("启动抓包代理失败：" + e.getMessage());
        }
        return status();
    }

    public synchronized Map<String, Object> stop() {
        if (systemProxyEnabled) {
            try {
                setSystemProxy(false);
            } catch (Exception ignore) {
                // best-effort restore
            }
        }
        running = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try {
                ss.close();
            } catch (Exception ignore) {
                // ignore
            }
        }
        return status();
    }

    @PreDestroy
    public void shutdown() {
        try {
            stop();
        } catch (Exception ignore) {
            // ignore
        }
        workers.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                ServerSocket ss = serverSocket;
                if (ss == null) {
                    break;
                }
                Socket cs = ss.accept();
                workers.submit(() -> handleClient(cs));
            } catch (Exception e) {
                if (running) {
                    lastError = "接受连接失败：" + e.getMessage();
                }
            }
        }
    }

    // ==================== status / API ====================

    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("running", running);
        out.put("port", port);
        List<String> ips = localIps();
        out.put("ips", ips);
        out.put("host", ips.isEmpty() ? "127.0.0.1" : ips.get(0));
        out.put("address", (ips.isEmpty() ? "127.0.0.1" : ips.get(0)) + ":" + port);
        out.put("localAddress", "127.0.0.1:" + port);
        out.put("os", osKind());
        out.put("systemProxyEnabled", systemProxyEnabled);
        out.put("lastError", lastError);
        out.put("caReady", caCert != null);
        out.put("caTrusted", checkTrustCached(false));
        out.put("caPath", dir.resolve("ca.cer").toString());
        out.put("caFingerprint", caCert == null ? "" : fingerprint(caCert, "SHA-256"));
        synchronized (lock) {
            out.put("total", records.size());
        }
        return out;
    }

    public Map<String, Object> listRequests() {
        List<Map<String, Object>> items = new ArrayList<>();
        synchronized (lock) {
            int n = Math.min(records.size(), LIST_LIMIT);
            for (int i = 0; i < n; i++) {
                items.add(summary(records.get(i)));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("items", items);
            out.put("total", records.size());
            return out;
        }
    }

    public Map<String, Object> getRequest(String id) {
        synchronized (lock) {
            for (Map<String, Object> r : records) {
                if (id.equals(r.get("id"))) {
                    return new LinkedHashMap<>(r);
                }
            }
        }
        throw new ApiException("抓包记录不存在（可能已被新的请求覆盖）");
    }

    /** 导出当前抓包记录为 HAR 1.2（按时间从旧到新）。 */
    public Map<String, Object> exportHar() {
        List<Map<String, Object>> entries = new ArrayList<>();
        synchronized (lock) {
            for (int i = records.size() - 1; i >= 0; i--) {
                Map<String, Object> r = records.get(i);
                Map<String, Object> e = new LinkedHashMap<>();
                long at = harLong(r.get("at"));
                long dur = harLong(r.get("durationMs"));
                e.put("startedDateTime", java.time.Instant.ofEpochMilli(at).toString());
                e.put("time", dur);
                Map<String, Object> req = new LinkedHashMap<>();
                req.put("method", harStr(r.get("method")));
                req.put("url", harStr(r.get("url")));
                req.put("httpVersion", harStr(r.get("protocol")));
                req.put("cookies", new ArrayList<>());
                req.put("headers", harHeaders(r.get("requestHeaders")));
                req.put("queryString", harQuery(harStr(r.get("path"))));
                req.put("headersSize", -1);
                req.put("bodySize", harLong(r.get("requestSize")));
                String reqCt = harHeaderValue(r.get("requestHeaders"), "content-type");
                String reqBody = harStr(r.get("requestBody"));
                if (!reqBody.isEmpty()) {
                    Map<String, Object> pd = new LinkedHashMap<>();
                    pd.put("mimeType", reqCt);
                    pd.put("text", reqBody);
                    req.put("postData", pd);
                }
                e.put("request", req);
                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("status", harLong(r.get("status")));
                resp.put("statusText", harStr(r.get("statusText")));
                resp.put("httpVersion", harStr(r.get("protocol")));
                resp.put("cookies", new ArrayList<>());
                resp.put("headers", harHeaders(r.get("responseHeaders")));
                Map<String, Object> content = new LinkedHashMap<>();
                content.put("size", harLong(r.get("responseSize")));
                content.put("mimeType", harStr(r.get("contentType")));
                content.put("text", harStr(r.get("responseBody")));
                if ("base64".equalsIgnoreCase(harStr(r.get("responseBodyEncoding")))) {
                    content.put("encoding", "base64");
                }
                resp.put("content", content);
                resp.put("redirectURL", harHeaderValue(r.get("responseHeaders"), "location"));
                resp.put("headersSize", -1);
                resp.put("bodySize", harLong(r.get("responseSize")));
                e.put("response", resp);
                e.put("cache", new LinkedHashMap<>());
                Map<String, Object> timings = new LinkedHashMap<>();
                timings.put("send", 0);
                timings.put("wait", dur);
                timings.put("receive", 0);
                e.put("timings", timings);
                e.put("serverIPAddress", harStr(r.get("host")));
                entries.add(e);
            }
        }
        Map<String, Object> creator = new LinkedHashMap<>();
        creator.put("name", "OpsTool Capture");
        creator.put("version", "0.4.0");
        Map<String, Object> log = new LinkedHashMap<>();
        log.put("version", "1.2");
        log.put("creator", creator);
        log.put("entries", entries);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("log", log);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, String>> harHeaders(Object o) {
        List<Map<String, String>> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            for (Object item : l) {
                if (item instanceof Map<?, ?> m) {
                    String name = harStr(m.get("name"));
                    if (name.isEmpty() || name.startsWith(":")) {
                        continue;
                    }
                    Map<String, String> hm = new LinkedHashMap<>();
                    hm.put("name", name);
                    hm.put("value", harStr(m.get("value")));
                    out.add(hm);
                }
            }
        }
        return out;
    }

    private static String harHeaderValue(Object o, String name) {
        if (o instanceof List<?> l) {
            for (Object item : l) {
                if (item instanceof Map<?, ?> m && name.equalsIgnoreCase(harStr(m.get("name")))) {
                    return harStr(m.get("value"));
                }
            }
        }
        return "";
    }

    private static List<Map<String, String>> harQuery(String path) {
        List<Map<String, String>> out = new ArrayList<>();
        int qi = path == null ? -1 : path.indexOf('?');
        if (qi < 0) {
            return out;
        }
        String qs = path.substring(qi + 1);
        int hi = qs.indexOf('#');
        if (hi >= 0) {
            qs = qs.substring(0, hi);
        }
        for (String part : qs.split("&")) {
            if (part.isEmpty()) {
                continue;
            }
            int idx = part.indexOf('=');
            String k = idx < 0 ? part : part.substring(0, idx);
            String v = idx < 0 ? "" : part.substring(idx + 1);
            try {
                k = java.net.URLDecoder.decode(k, StandardCharsets.UTF_8);
            } catch (Exception ignore) {
                // ignore
            }
            try {
                v = java.net.URLDecoder.decode(v, StandardCharsets.UTF_8);
            } catch (Exception ignore) {
                // ignore
            }
            Map<String, String> pair = new LinkedHashMap<>();
            pair.put("name", k);
            pair.put("value", v);
            out.add(pair);
        }
        return out;
    }

    private static String harStr(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static long harLong(Object o) {
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    public Map<String, Object> clearRequests() {
        synchronized (lock) {
            records.clear();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    private static String fingerprint(X509Certificate cert, String algo) {
        try {
            byte[] d = java.security.MessageDigest.getInstance(algo).digest(cert.getEncoded());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < d.length; i++) {
                if (i > 0) sb.append(':');
                sb.append(String.format("%02X", d[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private Boolean checkTrustCached(boolean force) {
        if (caCert == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        if (!force && caTrustChkAt > 0 && now - caTrustChkAt < 10000) {
            return caTrusted;
        }
        caTrustChkAt = now;
        try {
            caTrusted = checkCaTrusted();
        } catch (Exception e) {
            caTrusted = null;
        }
        return caTrusted;
    }

    /** Whether the local root CA is trusted in the current user's root store (Windows only; null = unknown). */
    private Boolean checkCaTrusted() {
        if (caCert == null || !isWindows()) {
            return null;
        }
        try {
            String sha1 = fingerprint(caCert, "SHA-1").replace(":", "");
            ProcessBuilder pb = new ProcessBuilder("certutil", "-user", "-store", "Root", sha1);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            try (InputStream in = p.getInputStream()) {
                in.readAllBytes();
            }
            boolean done = p.waitFor(6, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                return null;
            }
            return p.exitValue() == 0 ? Boolean.TRUE : Boolean.FALSE;
        } catch (Exception e) {
            return null;
        }
    }

    /** One-click install of the local CA into the current user's Trusted Root store (Windows). */
    public synchronized Map<String, Object> trustCa() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            ensureCa();
        } catch (Exception e) {
            out.put("ok", false);
            out.put("trusted", null);
            out.put("message", "初始化证书失败：" + e.getMessage());
            return out;
        }
        if (!isWindows()) {
            out.put("ok", false);
            out.put("trusted", checkTrustCached(true));
            out.put("message", "当前系统请按弹窗中的步骤手动安装并信任根证书");
            return out;
        }
        try {
            runCmd(new String[]{"certutil", "-user", "-addstore", "-f", "Root", dir.resolve("ca.cer").toString()}, 60);
            Boolean t = checkTrustCached(true);
            out.put("ok", Boolean.TRUE.equals(t));
            out.put("trusted", t);
            out.put("message", Boolean.TRUE.equals(t)
                    ? "证书已安装到当前用户「受信任的根证书颁发机构」，请重启浏览器（或关闭所有浏览器窗口后重新打开）再访问 HTTPS"
                    : "证书安装命令已执行，但暂未检测到信任状态，请稍后重试或按弹窗步骤手动安装");
        } catch (Exception e) {
            Boolean t = checkTrustCached(true);
            out.put("ok", Boolean.TRUE.equals(t));
            out.put("trusted", t);
            String m = e.getMessage() == null ? e.toString() : e.getMessage().trim();
            out.put("message", Boolean.TRUE.equals(t) ? "证书已信任" : "安装证书失败：" + m);
        }
        return out;
    }

    public byte[] caDer() {
        try {
            ensureCa();
            return caCert.getEncoded();
        } catch (Exception e) {
            throw new ApiException("证书尚未就绪：" + e.getMessage());
        }
    }

    public String caPem() {
        try {
            ensureCa();
            return pem("CERTIFICATE", caCert.getEncoded());
        } catch (Exception e) {
            throw new ApiException("证书尚未就绪：" + e.getMessage());
        }
    }

    private Map<String, Object> summary(Map<String, Object> r) {
        Map<String, Object> o = new LinkedHashMap<>();
        for (String k : new String[]{"id", "seq", "at", "method", "scheme", "host", "port", "path", "url", "protocol",
                "status", "statusText", "contentType", "mime", "durationMs", "requestSize", "responseSize", "error"}) {
            o.put(k, r.get(k));
        }
        return o;
    }

    // ==================== system proxy ====================

    public synchronized Map<String, Object> setSystemProxy(boolean enable) {
        String local = "127.0.0.1:" + port;
        String os = osKind();
        String msg;
        boolean ok = true;
        try {
            if ("win".equals(os)) {
                regAdd("ProxyEnable", "REG_DWORD", enable ? "1" : "0");
                if (enable) {
                    regAdd("ProxyServer", "REG_SZ", local);
                    regAdd("ProxyOverride", "REG_SZ", "localhost;127.*;<local>");
                }
                refreshWinInet();
                msg = enable ? "已开启系统代理：" + local + "（本机浏览器立即生效；如仍不生效请重启浏览器）" : "已关闭系统代理";
            } else if ("mac".equals(os)) {
                List<String> services = new ArrayList<>();
                String list = runCmd(new String[]{"networksetup", "-listallnetworkservices"}, 10);
                for (String line : list.split("\n")) {
                    line = line.trim();
                    if (!line.isEmpty() && !line.startsWith("*") && !line.contains("denotes that a network service is disabled")) {
                        services.add(line);
                    }
                }
                if (services.isEmpty()) {
                    throw new IOException("未找到可用的网络服务");
                }
                for (String svc : services) {
                    if (enable) {
                        runCmd(new String[]{"networksetup", "-setwebproxy", svc, "127.0.0.1", String.valueOf(port)}, 15);
                        runCmd(new String[]{"networksetup", "-setsecurewebproxy", svc, "127.0.0.1", String.valueOf(port)}, 15);
                    } else {
                        runCmd(new String[]{"networksetup", "-setwebproxystate", svc, "off"}, 15);
                        runCmd(new String[]{"networksetup", "-setsecurewebproxystate", svc, "off"}, 15);
                    }
                }
                msg = enable ? "已开启系统代理：" + local : "已关闭系统代理";
            } else {
                if (enable) {
                    runCmd(new String[]{"gsettings", "set", "org.gnome.system.proxy", "mode", "manual"}, 10);
                    runCmd(new String[]{"gsettings", "set", "org.gnome.system.proxy.http", "host", "127.0.0.1"}, 10);
                    runCmd(new String[]{"gsettings", "set", "org.gnome.system.proxy.http", "port", String.valueOf(port)}, 10);
                    runCmd(new String[]{"gsettings", "set", "org.gnome.system.proxy.https", "host", "127.0.0.1"}, 10);
                    runCmd(new String[]{"gsettings", "set", "org.gnome.system.proxy.https", "port", String.valueOf(port)}, 10);
                } else {
                    runCmd(new String[]{"gsettings", "set", "org.gnome.system.proxy", "mode", "none"}, 10);
                }
                msg = enable ? "已开启系统代理：" + local : "已关闭系统代理";
            }
            systemProxyEnabled = enable;
        } catch (Exception e) {
            ok = false;
            msg = "设置系统代理失败：" + (e.getMessage() == null ? e.toString() : e.getMessage().trim());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", ok);
        out.put("enabled", systemProxyEnabled);
        out.put("message", msg);
        return out;
    }

    private void refreshWinInet() {
        try {
            String ps = "$sig='[DllImport(\"wininet.dll\", SetLastError=true)] public static extern bool InternetSetOption(IntPtr hInternet, int dwOption, IntPtr lpBuffer, int dwBufferLength);';"
                    + "$t=Add-Type -MemberDefinition $sig -Name WinInetRefresh -Namespace OpsTool -PassThru -ErrorAction SilentlyContinue;"
                    + "if($t){[OpsTool.WinInetRefresh]::InternetSetOption([IntPtr]::Zero,39,[IntPtr]::Zero,0)|Out-Null;[OpsTool.WinInetRefresh]::InternetSetOption([IntPtr]::Zero,37,[IntPtr]::Zero,0)|Out-Null}";
            runCmd(new String[]{"powershell", "-NoProfile", "-Command", ps}, 10);
        } catch (Exception ignore) {
            // refreshing is best-effort
        }
    }

    private boolean windowsSystemProxyActive() {
        try {
            ProcessBuilder pb = new ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings", "/v", "ProxyEnable");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String out;
            try (InputStream in = p.getInputStream()) {
                out = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
            if (!java.util.regex.Pattern.compile("ProxyEnable\\s+REG_DWORD\\s+0x1\\b").matcher(out).find()) {
                return false;
            }
            ProcessBuilder pb2 = new ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings", "/v", "ProxyServer");
            pb2.redirectErrorStream(true);
            Process p2 = pb2.start();
            String out2;
            try (InputStream in = p2.getInputStream()) {
                out2 = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            p2.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
            return out2.contains(":" + port);
        } catch (Exception e) {
            return false;
        }
    }

    private void regAdd(String name, String type, String value) throws Exception {
        runCmd(new String[]{"reg", "add", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings", "/v", name, "/t", type, "/d", value, "/f"});
    }

    private static String runCmd(String[] cmd) throws Exception {
        return runCmd(cmd, 8);
    }

    private static String runCmd(String[] cmd, long timeoutSec) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String out;
        try (InputStream in = p.getInputStream()) {
            out = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        boolean done = p.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
            throw new IOException("命令执行超时");
        }
        if (p.exitValue() != 0) {
            throw new IOException(out.trim().isEmpty() ? ("退出码 " + p.exitValue()) : out.trim());
        }
        return out;
    }

    private static List<String> localIps() {
        List<String> out = new ArrayList<>();
        try {
            java.util.Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) {
                    continue;
                }
                java.util.Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress() && a.isSiteLocalAddress()) {
                        String ip = a.getHostAddress();
                        if (!out.contains(ip)) {
                            out.add(ip);
                        }
                    }
                }
            }
        } catch (Exception ignore) {
            // ignore
        }
        if (out.isEmpty()) {
            out.add("127.0.0.1");
        }
        return out;
    }

    // ==================== certificates ====================

    private synchronized void ensureCa() throws Exception {
        if (caCert != null && caKey != null && leafKeyPair != null && caContext != null) {
            return;
        }
        Files.createDirectories(dir);
        Path caFile = dir.resolve("ca.p12");
        if (Files.exists(caFile)) {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(caFile)) {
                ks.load(in, CA_PASS);
            }
            caKey = (PrivateKey) ks.getKey("ca", CA_PASS);
            caCert = (X509Certificate) ks.getCertificate("ca");
        } else {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048, RANDOM);
            KeyPair kp = kpg.generateKeyPair();
            long now = System.currentTimeMillis();
            X500Name subject = new X500Name("CN=OpsTool Capture Root CA, O=OpsTool, OU=Local Debug");
            JcaX509v3CertificateBuilder b = new JcaX509v3CertificateBuilder(
                    subject,
                    serial(),
                    new Date(now - 86400000L),
                    new Date(now + 3650L * 86400000L),
                    subject,
                    kp.getPublic());
            b.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
            b.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign | KeyUsage.digitalSignature));
            ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA").build(kp.getPrivate());
            X509Certificate cert = new JcaX509CertificateConverter().getCertificate(b.build(signer));
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(null, null);
            ks.setKeyEntry("ca", kp.getPrivate(), CA_PASS, new Certificate[]{cert});
            try (OutputStream out = Files.newOutputStream(caFile)) {
                ks.store(out, CA_PASS);
            }
            Files.write(dir.resolve("ca.cer"), cert.getEncoded());
            Files.writeString(dir.resolve("ca.pem"), pem("CERTIFICATE", cert.getEncoded()), StandardCharsets.UTF_8);
            caKey = kp.getPrivate();
            caCert = cert;
        }
        // ensure export files exist even for a previously created CA
        if (!Files.exists(dir.resolve("ca.cer"))) {
            Files.write(dir.resolve("ca.cer"), caCert.getEncoded());
        }
        if (!Files.exists(dir.resolve("ca.pem"))) {
            Files.writeString(dir.resolve("ca.pem"), pem("CERTIFICATE", caCert.getEncoded()), StandardCharsets.UTF_8);
        }
        if (leafKeyPair == null) {
            KeyPairGenerator kpg2 = KeyPairGenerator.getInstance("RSA");
            kpg2.initialize(2048, RANDOM);
            leafKeyPair = kpg2.generateKeyPair();
        }
        if (caContext == null) {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(null, null);
            ks.setKeyEntry("ca", caKey, CA_PASS, new Certificate[]{caCert});
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, CA_PASS);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf.getKeyManagers(), null, RANDOM);
            caContext = ctx;
        }
        if (upstreamContext == null) {
            TrustManager[] trustAll = new TrustManager[]{new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }};
            SSLContext uc = SSLContext.getInstance("TLS");
            uc.init(null, trustAll, RANDOM);
            upstreamContext = uc;
        }
    }

    private static java.math.BigInteger serial() {
        return new java.math.BigInteger(64, RANDOM).abs().add(java.math.BigInteger.ONE);
    }

    private SSLContext hostContext(String host) throws Exception {
        SSLContext cached = hostContexts.get(host);
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            ensureCa();
            cached = hostContexts.get(host);
            if (cached != null) {
                return cached;
            }
            long now = System.currentTimeMillis();
            boolean ip = host.matches("^\\d{1,3}(\\.\\d{1,3}){3}$");
            X500Name issuer = X500Name.getInstance(ASN1Sequence.getInstance(caCert.getSubjectX500Principal().getEncoded()));
            X500Name subject = new X500Name("CN=" + host);
            JcaX509v3CertificateBuilder b = new JcaX509v3CertificateBuilder(
                    issuer,
                    serial(),
                    new Date(now - 86400000L),
                    new Date(now + 365L * 86400000L),
                    subject,
                    leafKeyPair.getPublic());
            GeneralName gn = ip ? new GeneralName(GeneralName.iPAddress, host) : new GeneralName(GeneralName.dNSName, host);
            b.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(gn));
            b.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
            b.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature | KeyUsage.keyEncipherment));
            ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA").build(caKey);
            X509Certificate leaf = new JcaX509CertificateConverter().getCertificate(b.build(signer));
            KeyStore ks = KeyStore.getInstance("PKCS12");
            char[] pass = "opstool-leaf".toCharArray();
            ks.load(null, null);
            ks.setKeyEntry("leaf", leafKeyPair.getPrivate(), pass, new Certificate[]{leaf, caCert});
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, pass);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf.getKeyManagers(), null, RANDOM);
            hostContexts.put(host, ctx);
            return ctx;
        }
    }

    private static String pem(String type, byte[] der) {
        String b64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
        return "-----BEGIN " + type + "-----\n" + b64 + "\n-----END " + type + "-----\n";
    }

    private SSLSocket openUpstreamTls(String host, int port) throws Exception {
        SSLSocketFactory f = upstreamContext.getSocketFactory();
        SSLSocket up = (SSLSocket) f.createSocket();
        up.connect(new InetSocketAddress(host, port), 10000);
        up.setSoTimeout(30000);
        up.setUseClientMode(true);
        SSLParameters sp = up.getSSLParameters();
        sp.setApplicationProtocols(new String[]{"http/1.1"});
        up.setSSLParameters(sp);
        up.startHandshake();
        return up;
    }

    // ==================== proxy handling ====================

    private void handleClient(Socket cs) {
        String clientIp = cs.getInetAddress() == null ? "" : cs.getInetAddress().getHostAddress();
        try (Socket sock = cs) {
            sock.setSoTimeout(30000);
            InputStream rawIn = sock.getInputStream();
            OutputStream rawOut = sock.getOutputStream();
            String headBlock = readHeaderBlock(rawIn, 256 * 1024);
            if (headBlock == null || headBlock.trim().isEmpty()) {
                return;
            }
            HttpMsg req = parseHead(headBlock, true);
            if (req == null || req.method == null) {
                return;
            }
            if ("CONNECT".equalsIgnoreCase(req.method)) {
                handleConnect(sock, rawOut, req, clientIp);
            } else {
                handleHttp(rawIn, rawOut, req, clientIp);
            }
        } catch (Exception ignore) {
            // client disconnected or malformed request: nothing useful to record
        }
    }

    private void handleHttp(InputStream rawIn, OutputStream rawOut, HttpMsg req, String clientIp) {
        // 手机/其他设备可通过 http://<本机IP>:<端口>/__opstool/ca.cer 直接下载根证书
        String special = req.target == null ? "" : req.target;
        int qIdx = special.indexOf('?');
        if (qIdx >= 0) {
            special = special.substring(0, qIdx);
        }
        if (special.endsWith("/__opstool/ca.cer") || special.endsWith("/__opstool/ca.pem")) {
            try {
                boolean pem = special.endsWith(".pem");
                Path f = dir.resolve(pem ? "ca.pem" : "ca.cer");
                if (!Files.exists(f)) {
                    ensureCa();
                }
                byte[] data = Files.readAllBytes(f);
                String ct = pem ? "application/x-pem-file" : "application/x-x509-ca-cert";
                String head = "HTTP/1.1 200 OK\r\nContent-Type: " + ct
                        + "\r\nContent-Disposition: attachment; filename=\"" + f.getFileName() + "\""
                        + "\r\nContent-Length: " + data.length + "\r\nConnection: close\r\n\r\n";
                rawOut.write(head.getBytes(StandardCharsets.ISO_8859_1));
                rawOut.write(data);
                rawOut.flush();
            } catch (Exception e) {
                try {
                    writeSimpleResponse(rawOut, 500, "Internal Server Error", "证书导出失败：" + e.getMessage());
                } catch (Exception ignore) {
                    // ignore
                }
            }
            return;
        }
        String scheme = "http";
        String host;
        int port = 80;
        String path;
        String url;
        try {
            String target = req.target == null ? "" : req.target;
            if (target.startsWith("http://") || target.startsWith("https://")) {
                URL u = new URL(target);
                scheme = u.getProtocol();
                host = u.getHost();
                port = u.getPort() > 0 ? u.getPort() : ("https".equals(scheme) ? 443 : 80);
                path = (u.getFile() == null || u.getFile().isEmpty()) ? "/" : u.getFile();
                url = target;
            } else {
                String h = req.header("host");
                if (h == null || h.isBlank()) {
                    throw new IOException("缺少 Host 请求头");
                }
                String[] hp = splitHostPort(h.trim(), 80);
                host = hp[0];
                port = Integer.parseInt(hp[1]);
                path = target.isEmpty() ? "/" : target;
                url = "http://" + h.trim() + path;
            }
        } catch (Exception e) {
            writeSimpleResponse(rawOut, 400, "Bad Request", "无法解析代理请求：" + e.getMessage());
            return;
        }
        // let a client waiting for "100 Continue" send its body
        try {
            String expect = req.header("expect");
            if (expect != null && expect.toLowerCase().contains("100-continue") && req.header("content-length") != null) {
                rawOut.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                rawOut.flush();
            }
            req.body = readBody(rawIn, req, false, false);
        } catch (Exception e) {
            writeSimpleResponse(rawOut, 400, "Bad Request", "读取请求体失败：" + e.getMessage());
            return;
        }
        String hdrHost = (port == ("https".equals(scheme) ? 443 : 80)) ? host : host + ":" + port;
        long t0 = System.currentTimeMillis();
        HttpMsg resp = null;
        String error = null;
        try (Socket up = new Socket()) {
            up.connect(new InetSocketAddress(host, port), 10000);
            up.setSoTimeout(30000);
            OutputStream upOut = up.getOutputStream();
            upOut.write(serializeRequest(req, path, hdrHost));
            upOut.flush();
            resp = readResponse(new BufferedInputStream(up.getInputStream()), "HEAD".equalsIgnoreCase(req.method));
        } catch (Exception e) {
            error = friendlyNetError(e);
        }
        long dur = System.currentTimeMillis() - t0;
        addRecord(buildRecord(scheme, req, host, port, path, url, resp, error, dur, clientIp));
        try {
            if (resp != null) {
                rawOut.write(serializeResponse(resp, "HEAD".equalsIgnoreCase(req.method)));
                rawOut.flush();
            } else {
                writeSimpleResponse(rawOut, 502, "Bad Gateway", "OpsTool 抓包代理无法连接目标：" + error);
            }
        } catch (Exception ignore) {
            // client gone
        }
    }

    private void handleConnect(Socket cs, OutputStream rawOut, HttpMsg req, String clientIp) {
        String host;
        int port = 443;
        try {
            String[] hp = splitHostPort(req.target == null ? "" : req.target.trim(), 443);
            host = hp[0];
            port = Integer.parseInt(hp[1]);
        } catch (Exception e) {
            writeSimpleResponse(rawOut, 400, "Bad Request", "无效的 CONNECT 目标");
            return;
        }
        try {
            rawOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            rawOut.flush();
        } catch (Exception e) {
            return;
        }
        SSLContext hctx;
        try {
            hctx = hostContext(host);
        } catch (Exception e) {
            addErrorRecord("https", req, host, port, "/", "签发站点证书失败：" + e.getMessage(), 0, clientIp);
            return;
        }
        SSLSocket tls;
        try {
            SSLSocketFactory sf = hctx.getSocketFactory();
            tls = (SSLSocket) sf.createSocket(cs, host, port, false);
            tls.setUseClientMode(false);
            SSLParameters sp = tls.getSSLParameters();
            sp.setApplicationProtocols(new String[]{"http/1.1"});
            tls.setSSLParameters(sp);
            tls.setSoTimeout(30000);
            tls.startHandshake();
        } catch (Exception e) {
            addErrorRecord("https", req, host, port, "/", "TLS 握手失败（客户端需先信任 OpsTool 抓包 CA 证书）：" + friendlyNetError(e), 0, clientIp);
            return;
        }
        try (SSLSocket tlsSock = tls) {
            BufferedInputStream in = new BufferedInputStream(tlsSock.getInputStream());
            OutputStream out = tlsSock.getOutputStream();
            String headBlock = readHeaderBlock(in, 512 * 1024);
            if (headBlock == null) {
                return;
            }
            HttpMsg inner = parseHead(headBlock, true);
            if (inner == null) {
                return;
            }
            String expect = inner.header("expect");
            if (expect != null && expect.toLowerCase().contains("100-continue") && inner.header("content-length") != null) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
            }
            inner.body = readBody(in, inner, false, false);
            String path = (inner.target == null || inner.target.isEmpty()) ? "/" : inner.target;
            String hdrHost = port == 443 ? host : host + ":" + port;
            String url = "https://" + hdrHost + path;
            long t0 = System.currentTimeMillis();
            HttpMsg resp = null;
            String error = null;
            try {
                SSLSocket up = openUpstreamTls(host, port);
                try (SSLSocket upSock = up) {
                    OutputStream upOut = upSock.getOutputStream();
                    upOut.write(serializeRequest(inner, path, hdrHost));
                    upOut.flush();
                    resp = readResponse(new BufferedInputStream(upSock.getInputStream()), "HEAD".equalsIgnoreCase(inner.method));
                }
            } catch (Exception e) {
                error = friendlyNetError(e);
            }
            long dur = System.currentTimeMillis() - t0;
            addRecord(buildRecord("https", inner, host, port, path, url, resp, error, dur, clientIp));
            if (resp != null) {
                out.write(serializeResponse(resp, "HEAD".equalsIgnoreCase(inner.method)));
                out.flush();
            } else {
                writeSimpleResponse(out, 502, "Bad Gateway", "OpsTool 抓包代理无法连接目标：" + error);
            }
        } catch (Exception ignore) {
            // client closed TLS connection
        }
    }

    private static void writeSimpleResponse(OutputStream out, int status, String reason, String text) {
        try {
            byte[] body = text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 " + status + " " + reason + "\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                    + body.length + "\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
            out.flush();
        } catch (Exception ignore) {
            // ignore
        }
    }

    private static String[] splitHostPort(String hostPort, int defaultPort) {
        String h = hostPort;
        int p = defaultPort;
        if (hostPort.startsWith("[")) {
            int end = hostPort.indexOf(']');
            h = hostPort.substring(1, end);
            if (hostPort.length() > end + 2 && hostPort.charAt(end + 1) == ':') {
                p = Integer.parseInt(hostPort.substring(end + 2));
            }
        } else {
            int idx = hostPort.lastIndexOf(':');
            if (idx > 0 && hostPort.indexOf(':') == idx) {
                h = hostPort.substring(0, idx);
                p = Integer.parseInt(hostPort.substring(idx + 1));
            }
        }
        return new String[]{h, String.valueOf(p)};
    }

    private static String friendlyNetError(Throwable e) {
        if (e instanceof SocketTimeoutException) {
            return "连接或读取超时";
        }
        if (e instanceof ConnectException) {
            return "无法连接目标主机：" + (e.getMessage() == null ? "连接被拒绝" : e.getMessage());
        }
        if (e instanceof UnknownHostException) {
            return "无法解析域名：" + (e.getMessage() == null ? "" : e.getMessage());
        }
        String m = e.getMessage();
        return m == null ? e.getClass().getSimpleName() : m;
    }

    // ==================== HTTP parsing ====================

    private static class HttpMsg {
        String method;
        String target;
        String version = "HTTP/1.1";
        int status;
        String reason = "";
        byte[] body = new byte[0];
        final List<String[]> headers = new ArrayList<>();

        String header(String name) {
            for (String[] h : headers) {
                if (h[0].equalsIgnoreCase(name)) {
                    return h[1];
                }
            }
            return null;
        }

        boolean chunked() {
            String te = header("transfer-encoding");
            return te != null && te.toLowerCase().contains("chunked");
        }

        long contentLength() {
            String cl = header("content-length");
            if (cl == null) {
                return -1;
            }
            try {
                return Long.parseLong(cl.trim());
            } catch (Exception e) {
                return -1;
            }
        }
    }

    private static String readLine(InputStream in, int max) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        while (buf.size() < max) {
            int b = in.read();
            if (b < 0) {
                return buf.size() == 0 ? null : buf.toString(StandardCharsets.ISO_8859_1);
            }
            if (b == '\n') {
                byte[] arr = buf.toByteArray();
                int len = arr.length;
                if (len > 0 && arr[len - 1] == '\r') {
                    len--;
                }
                return new String(arr, 0, len, StandardCharsets.ISO_8859_1);
            }
            buf.write(b);
        }
        throw new IOException("行过长");
    }

    private static String readHeaderBlock(InputStream in, int max) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int state = 0;
        while (buf.size() < max) {
            int b = in.read();
            if (b < 0) {
                if (buf.size() == 0) {
                    return null;
                }
                return buf.toString(StandardCharsets.ISO_8859_1);
            }
            buf.write(b);
            // detect \r\n\r\n or \n\n
            if (b == '\n') {
                byte[] arr = buf.toByteArray();
                int n = arr.length;
                boolean crlf = n >= 4 && arr[n - 4] == '\r' && arr[n - 3] == '\n' && arr[n - 2] == '\r' && arr[n - 1] == '\n';
                boolean lf = n >= 2 && arr[n - 2] == '\n' && arr[n - 1] == '\n';
                if (crlf || lf) {
                    break;
                }
            }
            state++;
        }
        if (buf.size() >= max) {
            throw new IOException("请求头过大");
        }
        return buf.toString(StandardCharsets.ISO_8859_1);
    }

    private static HttpMsg parseHead(String head, boolean request) {
        HttpMsg m = new HttpMsg();
        String[] lines = head.split("\n");
        boolean first = true;
        for (String raw : lines) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            if (line.isEmpty()) {
                continue;
            }
            if (first) {
                first = false;
                if (request) {
                    String[] parts = line.split(" ", 3);
                    if (parts.length < 2) {
                        return null;
                    }
                    m.method = parts[0];
                    m.target = parts[1];
                    m.version = parts.length > 2 ? parts[2] : "HTTP/1.1";
                } else {
                    String[] parts = line.split(" ", 3);
                    if (parts.length < 2) {
                        return null;
                    }
                    m.version = parts[0];
                    try {
                        m.status = Integer.parseInt(parts[1]);
                    } catch (Exception e) {
                        m.status = 0;
                    }
                    m.reason = parts.length > 2 ? parts[2] : "";
                }
            } else {
                int ci = line.indexOf(':');
                if (ci > 0) {
                    m.headers.add(new String[]{line.substring(0, ci).trim(), line.substring(ci + 1).trim()});
                }
            }
        }
        return m;
    }

    private static byte[] readBody(InputStream in, HttpMsg m, boolean response, boolean headRequest) throws IOException {
        if (response) {
            if (headRequest || m.status == 204 || m.status == 304 || (m.status >= 100 && m.status < 200)) {
                return new byte[0];
            }
        }
        if (m.chunked()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (true) {
                String sizeLine = readLine(in, 4096);
                if (sizeLine == null) {
                    break;
                }
                int semi = sizeLine.indexOf(';');
                String hex = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
                if (hex.isEmpty()) {
                    continue;
                }
                int size;
                try {
                    size = Integer.parseInt(hex, 16);
                } catch (Exception e) {
                    throw new IOException("无效的分块长度: " + hex);
                }
                if (size == 0) {
                    // consume trailers
                    String t;
                    while ((t = readLine(in, 4096)) != null && !t.isEmpty()) {
                        // ignore trailers
                    }
                    break;
                }
                byte[] chunk = in.readNBytes(size);
                out.write(chunk);
                readLine(in, 16);
            }
            return out.toByteArray();
        }
        long cl = m.contentLength();
        if (cl >= 0) {
            if (cl > 128L * 1024 * 1024) {
                throw new IOException("内容过大（" + cl + " 字节）");
            }
            return cl == 0 ? new byte[0] : in.readNBytes((int) cl);
        }
        if (response) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 128 * 1024 * 1024) {
                    break;
                }
            }
            return out.toByteArray();
        }
        return new byte[0];
    }

    private static HttpMsg readResponse(InputStream in, boolean headRequest) throws IOException {
        for (int i = 0; i < 6; i++) {
            String head = readHeaderBlock(in, 512 * 1024);
            if (head == null || head.trim().isEmpty()) {
                throw new IOException("上游未返回响应");
            }
            HttpMsg m = parseHead(head, false);
            if (m == null) {
                throw new IOException("上游响应格式错误");
            }
            if (m.status >= 100 && m.status < 200 && m.status != 101) {
                continue;
            }
            m.body = readBody(in, m, true, headRequest);
            return m;
        }
        throw new IOException("上游返回了过多临时响应");
    }

    private static final String[] HOP_HEADERS = {"proxy-connection", "proxy-authorization", "connection", "keep-alive",
            "transfer-encoding", "te", "trailer", "upgrade"};

    private static boolean isHop(String name) {
        String n = name.toLowerCase();
        for (String h : HOP_HEADERS) {
            if (h.equals(n)) {
                return true;
            }
        }
        return false;
    }

    private static byte[] serializeRequest(HttpMsg req, String path, String hostHeader) {
        StringBuilder sb = new StringBuilder();
        sb.append(req.method).append(' ').append(path).append(' ').append(req.version == null ? "HTTP/1.1" : req.version).append("\r\n");
        boolean hasHost = false;
        boolean hasCt = false;
        for (String[] h : req.headers) {
            String name = h[0];
            if (isHop(name) || name.equalsIgnoreCase("content-length") || name.equalsIgnoreCase("expect")) {
                continue;
            }
            if (name.equalsIgnoreCase("host")) {
                hasHost = true;
                sb.append("Host: ").append(hostHeader).append("\r\n");
                continue;
            }
            if (name.equalsIgnoreCase("content-type")) {
                hasCt = true;
            }
            sb.append(name).append(": ").append(h[1]).append("\r\n");
        }
        if (!hasHost) {
            sb.append("Host: ").append(hostHeader).append("\r\n");
        }
        boolean bodyAllowed = "POST".equalsIgnoreCase(req.method) || "PUT".equalsIgnoreCase(req.method)
                || "PATCH".equalsIgnoreCase(req.method) || req.body.length > 0 || req.contentLength() >= 0;
        if (bodyAllowed) {
            sb.append("Content-Length: ").append(req.body.length).append("\r\n");
        }
        sb.append("Connection: close\r\n\r\n");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] headBytes = sb.toString().getBytes(StandardCharsets.ISO_8859_1);
        out.write(headBytes, 0, headBytes.length);
        out.write(req.body, 0, req.body.length);
        return out.toByteArray();
    }

    private static byte[] serializeResponse(HttpMsg resp, boolean headRequest) {
        StringBuilder sb = new StringBuilder();
        sb.append(resp.version == null ? "HTTP/1.1" : resp.version).append(' ').append(resp.status).append(' ').append(resp.reason == null ? "" : resp.reason).append("\r\n");
        boolean noBody = headRequest || resp.status == 204 || resp.status == 304 || (resp.status >= 100 && resp.status < 200);
        boolean hasCl = false;
        for (String[] h : resp.headers) {
            String name = h[0];
            if (isHop(name) || name.equalsIgnoreCase("content-length")) {
                if (name.equalsIgnoreCase("content-length")) {
                    hasCl = true;
                }
                continue;
            }
            sb.append(name).append(": ").append(h[1]).append("\r\n");
        }
        if (noBody) {
            if (hasCl && headRequest) {
                sb.append("Content-Length: ").append(resp.body.length).append("\r\n");
            }
        } else {
            sb.append("Content-Length: ").append(resp.body.length).append("\r\n");
        }
        sb.append("Connection: close\r\n\r\n");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] headBytes = sb.toString().getBytes(StandardCharsets.ISO_8859_1);
        out.write(headBytes, 0, headBytes.length);
        if (!noBody) {
            out.write(resp.body, 0, resp.body.length);
        }
        return out.toByteArray();
    }

    // ==================== records ====================

    private void addErrorRecord(String scheme, HttpMsg req, String host, int port, String path, String error, int status, String clientIp) {
        Map<String, Object> rec = new LinkedHashMap<>();
        long s = seq.incrementAndGet();
        rec.put("id", "c" + s);
        rec.put("seq", s);
        rec.put("at", System.currentTimeMillis());
        rec.put("method", req == null ? "CONNECT" : req.method);
        rec.put("scheme", scheme);
        rec.put("host", host);
        rec.put("port", port);
        rec.put("path", path);
        rec.put("url", scheme + "://" + host + (("https".equals(scheme) && port == 443) || ("http".equals(scheme) && port == 80) ? "" : ":" + port) + path);
        rec.put("protocol", "HTTP/1.1");
        rec.put("status", status);
        rec.put("statusText", "");
        rec.put("contentType", "");
        rec.put("mime", "binary");
        rec.put("durationMs", 0);
        rec.put("requestSize", 0);
        rec.put("responseSize", 0);
        rec.put("error", error);
        rec.put("requestHeaders", headersToList(req == null ? null : req.headers));
        rec.put("responseHeaders", new ArrayList<>());
        rec.put("requestBody", "");
        rec.put("requestBodyEncoding", "utf8");
        rec.put("requestBodyTruncated", false);
        rec.put("responseBody", "");
        rec.put("responseBodyEncoding", "utf8");
        rec.put("responseBodyTruncated", false);
        rec.put("responseNote", "");
        rec.put("clientIp", clientIp);
        addRecord(rec);
    }

    private Map<String, Object> buildRecord(String scheme, HttpMsg req, String host, int port, String path, String url,
                                            HttpMsg resp, String error, long dur, String clientIp) {
        Map<String, Object> rec = new LinkedHashMap<>();
        long s = seq.incrementAndGet();
        rec.put("id", "c" + s);
        rec.put("seq", s);
        rec.put("at", System.currentTimeMillis());
        rec.put("method", req.method);
        rec.put("scheme", scheme);
        rec.put("host", host);
        rec.put("port", port);
        rec.put("path", path);
        rec.put("url", url);
        rec.put("protocol", req.version == null ? "HTTP/1.1" : req.version);
        rec.put("status", resp == null ? 0 : resp.status);
        rec.put("statusText", resp == null ? "" : (resp.reason == null ? "" : resp.reason));
        String ct = resp == null ? "" : (resp.header("content-type") == null ? "" : resp.header("content-type"));
        rec.put("contentType", ct);
        rec.put("mime", mimeCategory(ct));
        rec.put("durationMs", dur);
        rec.put("requestSize", req.body.length);
        rec.put("responseSize", resp == null ? 0 : resp.body.length);
        rec.put("error", error == null ? "" : error);
        rec.put("clientIp", clientIp);
        rec.put("requestHeaders", headersToList(req.headers));
        rec.put("responseHeaders", headersToList(resp == null ? null : resp.headers));

        Map<String, Object> rb = captureBody(req.body, req.header("content-type"), req.header("content-encoding"));
        rec.put("requestBody", rb.get("text"));
        rec.put("requestBodyEncoding", rb.get("encoding"));
        rec.put("requestBodyTruncated", rb.get("truncated"));
        Map<String, Object> sb = resp == null ? captureBody(null, null, null)
                : captureBody(resp.body, resp.header("content-type"), resp.header("content-encoding"));
        rec.put("responseBody", sb.get("text"));
        rec.put("responseBodyEncoding", sb.get("encoding"));
        rec.put("responseBodyTruncated", sb.get("truncated"));
        rec.put("responseNote", sb.get("note") == null ? "" : sb.get("note"));
        return rec;
    }

    private void addRecord(Map<String, Object> rec) {
        synchronized (lock) {
            records.add(0, rec);
            while (records.size() > MAX_RECORDS) {
                records.remove(records.size() - 1);
            }
        }
    }

    private static List<Map<String, String>> headersToList(List<String[]> headers) {
        List<Map<String, String>> out = new ArrayList<>();
        if (headers != null) {
            for (String[] h : headers) {
                Map<String, String> m = new LinkedHashMap<>();
                m.put("name", h[0]);
                m.put("value", h[1]);
                out.add(m);
            }
        }
        return out;
    }

    private static Map<String, Object> captureBody(byte[] raw, String contentType, String contentEncoding) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("text", "");
        out.put("encoding", "utf8");
        out.put("truncated", false);
        out.put("note", "");
        if (raw == null || raw.length == 0) {
            return out;
        }
        byte[] data = raw;
        String note = "";
        String ce = contentEncoding == null ? "" : contentEncoding.toLowerCase();
        try {
            if (ce.contains("gzip")) {
                data = readLimited(new GZIPInputStream(new ByteArrayInputStream(raw)), MAX_BODY_CAPTURE);
                note = "已自动解压 gzip 显示";
            } else if (ce.contains("deflate")) {
                data = readLimited(new InflaterInputStream(new ByteArrayInputStream(raw)), MAX_BODY_CAPTURE);
                note = "已自动解压 deflate 显示";
            }
        } catch (Exception ignore) {
            data = raw;
            note = "";
        }
        boolean truncated = data.length > MAX_BODY_CAPTURE;
        if (truncated) {
            data = java.util.Arrays.copyOf(data, MAX_BODY_CAPTURE);
        }
        boolean text = looksText(contentType, data);
        if (text) {
            out.put("text", new String(data, StandardCharsets.UTF_8));
            out.put("encoding", "utf8");
        } else {
            out.put("text", Base64.getEncoder().encodeToString(data));
            out.put("encoding", "base64");
        }
        out.put("truncated", truncated);
        out.put("note", note);
        return out;
    }

    private static byte[] readLimited(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        try (InputStream s = in) {
            while ((n = s.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > limit) {
                    break;
                }
            }
        }
        return out.toByteArray();
    }

    private static boolean isTextContentType(String ct) {
        String c = ct == null ? "" : ct.toLowerCase();
        return c.startsWith("text/") || c.contains("json") || c.contains("xml") || c.contains("javascript")
                || c.contains("ecmascript") || c.contains("x-www-form-urlencoded") || c.contains("yaml")
                || c.contains("graphql") || c.contains("html") || c.contains("css") || c.contains("csv");
    }

    private static boolean looksText(String contentType, byte[] data) {
        if (isTextContentType(contentType)) {
            return true;
        }
        if (data.length == 0) {
            return true;
        }
        int check = Math.min(data.length, 2048);
        int control = 0;
        for (int i = 0; i < check; i++) {
            int b = data[i] & 0xff;
            if (b == 0) {
                return false;
            }
            if (b < 9 || (b > 13 && b < 32)) {
                control++;
            }
        }
        return control * 20 < check;
    }

    private static String mimeCategory(String contentType) {
        String c = contentType == null ? "" : contentType.toLowerCase();
        if (c.contains("json")) {
            return "json";
        }
        if (c.contains("xml")) {
            return "xml";
        }
        if (c.contains("html")) {
            return "html";
        }
        if (c.contains("javascript") || c.contains("ecmascript")) {
            return "js";
        }
        if (c.startsWith("image/")) {
            return "image";
        }
        if (c.startsWith("audio/") || c.startsWith("video/")) {
            return "media";
        }
        if (c.startsWith("text/") || c.contains("x-www-form-urlencoded") || c.contains("yaml")) {
            return "text";
        }
        return "binary";
    }
}
