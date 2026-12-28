package com.opstool.service;

import com.opstool.store.ApiRequestStore;
import com.opstool.util.ApiException;
import org.springframework.stereotype.Service;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Executes API requests on behalf of the 测试 → API 请求 panel (avoids browser CORS, supports custom
 * headers, redirects, self-signed TLS and gzip responses).
 */
@Service
public class ApiRequestService {

    private static final int MAX_DISPLAY = 2 * 1024 * 1024;
    private static final Set<String> RESTRICTED_HEADERS = Set.of("connection", "content-length", "expect", "host", "upgrade");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ApiRequestStore store;

    public ApiRequestService(ApiRequestStore store) {
        this.store = store;
    }

    private static Map<String, Object> map(Object o) {
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                out.put(String.valueOf(e.getKey()), e.getValue());
            }
            return out;
        }
        return new LinkedHashMap<>();
    }

    private static List<Map<String, Object>> listOf(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            for (Object item : l) {
                if (item instanceof Map<?, ?>) {
                    out.add(map(item));
                }
            }
        }
        return out;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    public Map<String, Object> send(Map<String, Object> req) {
        return send(req, true);
    }

    /**
     * @param recordHistory 是否写入请求历史（接口测试批量运行时传 false，避免污染历史记录）
     */
    public Map<String, Object> send(Map<String, Object> req, boolean recordHistory) {
        long start = System.currentTimeMillis();
        Map<String, Object> out = new LinkedHashMap<>();
        String method = str(req.get("method")).trim().toUpperCase(Locale.ROOT);
        if (method.isEmpty()) {
            method = "GET";
        }
        String url = str(req.get("url")).trim();
        Map<String, Object> options = map(req.get("options"));
        Map<String, Object> auth = map(req.get("auth"));
        int timeoutSec = 30;
        try {
            timeoutSec = Integer.parseInt(str(options.get("timeoutSec")).trim());
        } catch (Exception ignore) {
            // default
        }
        timeoutSec = Math.max(1, Math.min(300, timeoutSec));
        boolean follow = !Boolean.FALSE.equals(options.get("followRedirect")) && !"false".equalsIgnoreCase(str(options.get("followRedirect")));
        boolean ignoreSsl = Boolean.TRUE.equals(options.get("ignoreSsl")) || "true".equalsIgnoreCase(str(options.get("ignoreSsl")));
        try {
            if (url.isEmpty()) {
                throw new ApiException("请输入请求 URL");
            }
            if (!url.matches("(?i)^https?://.*")) {
                url = "http://" + url;
            }
            List<String[]> headers = new ArrayList<>();
            for (Map<String, Object> h : listOf(req.get("headers"))) {
                boolean enabled = !Boolean.FALSE.equals(h.get("enabled")) && !"false".equalsIgnoreCase(str(h.get("enabled")));
                String key = str(h.get("key")).trim();
                if (enabled && !key.isEmpty()) {
                    headers.add(new String[]{key, str(h.get("value"))});
                }
            }
            String authType = str(auth.get("type")).trim().toLowerCase(Locale.ROOT);
            if ("bearer".equals(authType)) {
                String token = str(auth.get("token")).trim();
                if (!token.isEmpty()) {
                    headers.add(new String[]{"Authorization", "Bearer " + token});
                }
            } else if ("basic".equals(authType)) {
                String user = str(auth.get("username"));
                String pass = str(auth.get("password"));
                headers.add(new String[]{"Authorization", "Basic " + Base64.getEncoder().encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8))});
            } else if ("apikey".equals(authType)) {
                String kn = str(auth.get("apiKeyName")).trim();
                String kv = str(auth.get("apiKeyValue"));
                if (!kn.isEmpty()) {
                    if ("query".equalsIgnoreCase(str(auth.get("apiKeyIn")))) {
                        url = appendQuery(url, kn, kv);
                    } else {
                        headers.add(new String[]{kn, kv});
                    }
                }
            }
            String bodyType = str(req.get("bodyType")).trim().toLowerCase(Locale.ROOT);
            if (bodyType.isEmpty()) {
                bodyType = "none";
            }
            byte[] bodyBytes = null;
            boolean hasCt = headers.stream().anyMatch(h -> h[0].equalsIgnoreCase("content-type"));
            boolean noBodyMethod = "GET".equals(method) || "HEAD".equals(method);
            if (!noBodyMethod && !"none".equals(bodyType)) {
                if ("json".equals(bodyType) || "raw".equals(bodyType)) {
                    String text = str(req.get("body"));
                    if ("json".equals(bodyType) || !text.isEmpty()) {
                        bodyBytes = text.getBytes(StandardCharsets.UTF_8);
                        if (!hasCt) {
                            String ct = "json".equals(bodyType) ? "application/json" : (str(req.get("rawContentType")).trim().isEmpty() ? "text/plain" : str(req.get("rawContentType")).trim());
                            headers.add(new String[]{"Content-Type", ct});
                        }
                    }
                } else if ("form-urlencoded".equals(bodyType)) {
                    StringBuilder sb = new StringBuilder();
                    for (Map<String, Object> f : listOf(req.get("formFields"))) {
                        boolean enabled = !Boolean.FALSE.equals(f.get("enabled")) && !"false".equalsIgnoreCase(str(f.get("enabled")));
                        String k = str(f.get("key"));
                        if (!enabled || k.isEmpty()) {
                            continue;
                        }
                        if (sb.length() > 0) {
                            sb.append('&');
                        }
                        sb.append(URLEncoder.encode(k, StandardCharsets.UTF_8)).append('=').append(URLEncoder.encode(str(f.get("value")), StandardCharsets.UTF_8));
                    }
                    bodyBytes = sb.toString().getBytes(StandardCharsets.UTF_8);
                    if (!hasCt) {
                        headers.add(new String[]{"Content-Type", "application/x-www-form-urlencoded"});
                    }
                } else if ("form-data".equals(bodyType)) {
                    String boundary = "----OpsToolBoundary" + Long.toHexString(System.nanoTime());
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    for (Map<String, Object> f : listOf(req.get("formFields"))) {
                        boolean enabled = !Boolean.FALSE.equals(f.get("enabled")) && !"false".equalsIgnoreCase(str(f.get("enabled")));
                        String k = str(f.get("key"));
                        if (!enabled || k.isEmpty()) {
                            continue;
                        }
                        String fileName = str(f.get("fileName"));
                        String fileBase64 = str(f.get("fileBase64"));
                        baos.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
                        if (!fileName.isEmpty() && !fileBase64.isEmpty()) {
                            byte[] fileBytes;
                            try {
                                fileBytes = Base64.getDecoder().decode(fileBase64);
                            } catch (Exception e) {
                                throw new ApiException("文件「" + fileName + "」内容无法解析（Base64 解码失败）");
                            }
                            baos.write(("Content-Disposition: form-data; name=\"" + k.replace("\"", "%22") + "\"; filename=\"" + fileName.replace("\"", "%22") + "\"\r\n").getBytes(StandardCharsets.UTF_8));
                            baos.write("Content-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.UTF_8));
                            baos.write(fileBytes);
                        } else {
                            baos.write(("Content-Disposition: form-data; name=\"" + k.replace("\"", "%22") + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                            baos.write(str(f.get("value")).getBytes(StandardCharsets.UTF_8));
                        }
                        baos.write("\r\n".getBytes(StandardCharsets.UTF_8));
                    }
                    baos.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
                    bodyBytes = baos.toByteArray();
                    if (!hasCt) {
                        headers.add(new String[]{"Content-Type", "multipart/form-data; boundary=" + boundary});
                    }
                }
            }
            HttpClient.Builder cb = HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(Math.min(timeoutSec, 30)))
                    .followRedirects(follow ? HttpClient.Redirect.NORMAL : HttpClient.Redirect.NEVER);
            String proxy = str(options.get("proxy")).trim();
            if (!proxy.isEmpty()) {
                cb.proxy(proxySelector(proxy));
            }
            if (ignoreSsl) {
                SSLContext sc = trustAllContext();
                SSLParameters sp = new SSLParameters();
                sp.setEndpointIdentificationAlgorithm("");
                cb.sslContext(sc);
                cb.sslParameters(sp);
            }
            HttpClient client = cb.build();
            URI uri = URI.create(encodeUrl(url));
            HttpRequest.Builder rb = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(timeoutSec));
            for (String[] h : headers) {
                String lname = h[0].toLowerCase(Locale.ROOT);
                if (RESTRICTED_HEADERS.contains(lname)) {
                    continue;
                }
                try {
                    rb.header(h[0], h[1]);
                } catch (Exception ignore) {
                    // skip illegal header names/values
                }
            }
            HttpRequest.BodyPublisher publisher = bodyBytes == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(bodyBytes);
            rb.method(method, publisher);
            HttpResponse<byte[]> resp;
            try {
                resp = client.send(rb.build(), HttpResponse.BodyHandlers.ofByteArray());
            } catch (HttpTimeoutException e) {
                throw new ApiException("请求超时（" + timeoutSec + " 秒）");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ApiException("请求已中断");
            } catch (Exception e) {
                throw new ApiException(friendlyError(e));
            }
            int status = resp.statusCode();
            byte[] rawBody = resp.body() == null ? new byte[0] : resp.body();
            List<Map<String, String>> respHeaders = new ArrayList<>();
            String contentType = "";
            String contentEncoding = "";
            for (Map.Entry<String, List<String>> e : resp.headers().map().entrySet()) {
                String name = e.getKey();
                List<String> values = e.getValue() == null ? List.of() : e.getValue();
                if (name.equalsIgnoreCase("content-type") && !values.isEmpty()) {
                    contentType = values.get(0);
                    hmPut(respHeaders, name, values.get(0));
                    for (int i = 1; i < values.size(); i++) {
                        hmPut(respHeaders, name, values.get(i));
                    }
                    continue;
                }
                if (name.equalsIgnoreCase("content-encoding") && !values.isEmpty()) {
                    contentEncoding = values.get(0);
                }
                for (String v : values) {
                    hmPut(respHeaders, name, v);
                }
            }
            byte[] display = rawBody;
            String note = "";
            String ce = contentEncoding.toLowerCase(Locale.ROOT);
            try {
                if (ce.contains("gzip")) {
                    display = readLimited(new GZIPInputStream(new ByteArrayInputStream(rawBody)), MAX_DISPLAY);
                    note = "已自动解压 gzip 显示";
                } else if (ce.contains("deflate")) {
                    display = readLimited(new InflaterInputStream(new ByteArrayInputStream(rawBody)), MAX_DISPLAY);
                    note = "已自动解压 deflate 显示";
                }
            } catch (Exception ignore) {
                display = rawBody;
                note = "";
            }
            boolean truncated = display.length > MAX_DISPLAY;
            if (truncated) {
                display = java.util.Arrays.copyOf(display, MAX_DISPLAY);
            }
            boolean text = looksText(contentType, display);
            String bodyText = text ? decodeText(display, contentType) : Base64.getEncoder().encodeToString(display);
            out.put("ok", true);
            out.put("status", status);
            out.put("statusText", reasonPhrase(status));
            out.put("headers", respHeaders);
            out.put("contentType", contentType);
            out.put("body", bodyText);
            out.put("bodyEncoding", text ? "utf8" : "base64");
            out.put("truncated", truncated);
            out.put("note", note);
            out.put("bodySize", rawBody.length);
            out.put("durationMs", System.currentTimeMillis() - start);
            out.put("url", url);
            out.put("method", method);
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("method", method);
            summary.put("url", url);
            summary.put("status", status);
            summary.put("statusText", out.get("statusText"));
            summary.put("ok", true);
            summary.put("error", "");
            summary.put("durationMs", out.get("durationMs"));
            summary.put("bodySize", rawBody.length);
            if (recordHistory) {
                try {
                    out.put("historyId", store.addHistory(req, summary).get("id"));
                } catch (Exception ignore) {
                    // history is best-effort
                }
            }
            return out;
        } catch (ApiException e) {
            return errorResult(out, req, method, url, e.getMessage(), start, recordHistory);
        } catch (Exception e) {
            return errorResult(out, req, method, url, friendlyError(e), start, recordHistory);
        }
    }

    private static void hmPut(List<Map<String, String>> list, String name, String value) {
        Map<String, String> hm = new LinkedHashMap<>();
        hm.put("name", name);
        hm.put("value", value);
        list.add(hm);
    }

    private Map<String, Object> errorResult(Map<String, Object> out, Map<String, Object> req, String method, String url, String error, long start, boolean recordHistory) {
        long dur = System.currentTimeMillis() - start;
        out.clear();
        out.put("ok", false);
        out.put("error", error);
        out.put("status", 0);
        out.put("statusText", "");
        out.put("headers", new ArrayList<>());
        out.put("body", "");
        out.put("bodyEncoding", "utf8");
        out.put("bodySize", 0);
        out.put("durationMs", dur);
        out.put("method", method);
        out.put("url", url);
        if (recordHistory) {
            try {
                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("method", method);
                summary.put("url", url);
                summary.put("status", 0);
                summary.put("statusText", "");
                summary.put("ok", false);
                summary.put("error", error);
                summary.put("durationMs", dur);
                summary.put("bodySize", 0);
                out.put("historyId", store.addHistory(req, summary).get("id"));
            } catch (Exception ignore) {
                // ignore
            }
        }
        return out;
    }

    /**
     * 下载 OpenAPI / Swagger 等文档（走后端避免浏览器跨域限制），返回文本内容。
     */
    public Map<String, Object> fetchUrl(String rawUrl) {
        String url = rawUrl == null ? "" : rawUrl.trim();
        if (url.isEmpty()) {
            throw new ApiException("请输入文档 URL");
        }
        if (!url.matches("(?i)^https?://.*")) {
            url = "https://" + url;
        }
        try {
            HttpClient client = HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(10))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .sslContext(trustAllContext())
                    .build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json, application/yaml, application/x-yaml, text/yaml, text/plain, */*")
                    .header("User-Agent", "OpsTool/0.3")
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            int status = resp.statusCode();
            if (status >= 400) {
                throw new ApiException("下载文档失败：HTTP " + status + "（" + url + "）");
            }
            byte[] raw = resp.body() == null ? new byte[0] : resp.body();
            if (raw.length > 10 * 1024 * 1024) {
                throw new ApiException("文档过大（超过 10MB），请先下载到本地再使用「导入文件」");
            }
            String contentType = resp.headers().firstValue("content-type").orElse("");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("status", status);
            out.put("url", url);
            out.put("contentType", contentType);
            out.put("text", new String(raw, StandardCharsets.UTF_8));
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("下载文档失败：" + friendlyError(e));
        }
    }

    private static java.net.ProxySelector proxySelector(String proxy) {
        String p = proxy == null ? "" : proxy.trim();
        if (p.isEmpty()) {
            return null;
        }
        if (!p.contains("://")) {
            p = "http://" + p;
        }
        URI u;
        try {
            u = URI.create(p);
        } catch (Exception e) {
            throw new ApiException("代理地址格式不正确：" + proxy + "（示例：http://127.0.0.1:7890）");
        }
        String host = u.getHost();
        int port = u.getPort();
        if (host == null || host.isEmpty()) {
            throw new ApiException("代理地址格式不正确：" + proxy + "（示例：http://127.0.0.1:7890）");
        }
        if (port <= 0) {
            port = 80;
        }
        return java.net.ProxySelector.of(new java.net.InetSocketAddress(host, port));
    }

    private static String friendlyError(Throwable e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof UnknownHostException) {
                return "无法解析域名：" + (t.getMessage() == null ? "" : t.getMessage());
            }
            if (t instanceof ConnectException) {
                return "无法连接目标主机：" + (t.getMessage() == null ? "连接被拒绝" : t.getMessage());
            }
            if (t instanceof javax.net.ssl.SSLHandshakeException) {
                return "SSL 握手失败：" + (t.getMessage() == null ? "" : t.getMessage()) + "（自签名证书可勾选「忽略 HTTPS 证书」）";
            }
            if (t instanceof java.nio.channels.UnresolvedAddressException) {
                return "无法解析目标地址";
            }
            t = t.getCause();
        }
        String m = e.getMessage();
        if (m == null || m.isBlank()) {
            m = e.getClass().getSimpleName();
        }
        if (m.contains("invalid URI") || m.contains("Illegal character in")) {
            return "URL 格式不正确：" + m;
        }
        return m;
    }

    private static SSLContext trustAllContext() throws Exception {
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
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, trustAll, RANDOM);
        return ctx;
    }

    private static String appendQuery(String url, String key, String value) {
        String base = url;
        String frag = "";
        int hi = url.indexOf('#');
        if (hi >= 0) {
            base = url.substring(0, hi);
            frag = url.substring(hi);
        }
        String pair = URLEncoder.encode(key, StandardCharsets.UTF_8) + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8);
        return base + (base.contains("?") ? "&" : "?") + pair + frag;
    }

    /** Percent-encode spaces and non-ASCII characters while keeping already-encoded sequences intact. */
    private static String encodeUrl(String url) {
        boolean ascii = true;
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == ' ' || c > 0x7e || c < 0x21) {
                ascii = false;
                break;
            }
        }
        if (ascii) {
            return url;
        }
        StringBuilder enc = new StringBuilder();
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == ' ') {
                enc.append("%20");
            } else if (c > 0x7e || c < 0x21) {
                byte[] bytes = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                for (byte b : bytes) {
                    enc.append('%').append(String.format("%02X", b & 0xff));
                }
            } else {
                enc.append(c);
            }
        }
        return enc.toString();
    }

    private static String decodeText(byte[] bytes, String contentType) {
        java.nio.charset.Charset cs = StandardCharsets.UTF_8;
        try {
            if (contentType != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("charset\\s*=\\s*\"?([\\w\\-]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(contentType);
                if (m.find()) {
                    cs = java.nio.charset.Charset.forName(m.group(1));
                }
            }
        } catch (Exception ignore) {
            cs = StandardCharsets.UTF_8;
        }
        return new String(bytes, cs);
    }

    private static boolean isTextContentType(String ct) {
        String c = ct == null ? "" : ct.toLowerCase(Locale.ROOT);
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

    private static String reasonPhrase(int status) {
        switch (status) {
            case 100: return "Continue";
            case 101: return "Switching Protocols";
            case 200: return "OK";
            case 201: return "Created";
            case 202: return "Accepted";
            case 204: return "No Content";
            case 206: return "Partial Content";
            case 301: return "Moved Permanently";
            case 302: return "Found";
            case 303: return "See Other";
            case 304: return "Not Modified";
            case 307: return "Temporary Redirect";
            case 308: return "Permanent Redirect";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 408: return "Request Timeout";
            case 409: return "Conflict";
            case 410: return "Gone";
            case 413: return "Payload Too Large";
            case 415: return "Unsupported Media Type";
            case 422: return "Unprocessable Entity";
            case 429: return "Too Many Requests";
            case 500: return "Internal Server Error";
            case 501: return "Not Implemented";
            case 502: return "Bad Gateway";
            case 503: return "Service Unavailable";
            case 504: return "Gateway Timeout";
            default: return "";
        }
    }
}
