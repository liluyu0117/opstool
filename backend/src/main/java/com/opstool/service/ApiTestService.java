package com.opstool.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opstool.util.ApiException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 接口测试运行器：顺序执行用例，支持 {{变量}} 替换、断言与变量提取（提取的变量可供后续用例使用）。
 */
@Service
public class ApiTestService {

    private static final Object MISSING = new Object();
    private static final Pattern VAR_PATTERN = Pattern.compile("\\{\\{\\s*([^{}\\s]+)\\s*}}");

    private final ApiRequestService apiRequestService;
    private final ObjectMapper mapper = new ObjectMapper();

    public ApiTestService(ApiRequestService apiRequestService) {
        this.apiRequestService = apiRequestService;
    }

    public Map<String, Object> run(Map<String, Object> body) {
        List<Map<String, Object>> caseList = new ArrayList<>();
        if (body != null && body.get("cases") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m) {
                    caseList.add(stringKeyMap(m));
                }
            }
        }
        if (caseList.isEmpty() && body != null && body.get("case") instanceof Map<?, ?> single) {
            caseList.add(stringKeyMap(single));
        }
        if (caseList.isEmpty()) {
            throw new ApiException("没有可运行的测试用例");
        }
        if (caseList.size() > 200) {
            caseList = new ArrayList<>(caseList.subList(0, 200));
        }
        Map<String, Object> vars = new LinkedHashMap<>();
        if (body != null && body.get("vars") instanceof Map<?, ?> vm) {
            for (Map.Entry<?, ?> e : vm.entrySet()) {
                String k = String.valueOf(e.getKey()).trim();
                if (!k.isEmpty()) {
                    vars.put(k, e.getValue() == null ? "" : String.valueOf(e.getValue()));
                }
            }
        }
        List<Map<String, Object>> results = new ArrayList<>();
        int passed = 0;
        for (Map<String, Object> c : caseList) {
            Map<String, Object> r = runOne(c, vars);
            results.add(r);
            if (Boolean.TRUE.equals(r.get("ok"))) {
                passed++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", passed == results.size());
        out.put("total", results.size());
        out.put("passed", passed);
        out.put("failed", results.size() - passed);
        out.put("results", results);
        out.put("vars", vars);
        return out;
    }

    private Map<String, Object> runOne(Map<String, Object> c, Map<String, Object> vars) {
        Map<String, Object> result = new LinkedHashMap<>();
        String name = str(c.get("name")).trim();
        if (name.isEmpty()) {
            name = "未命名用例";
        }
        result.put("name", name);
        result.put("suite", str(c.get("suite")).trim());
        result.put("ok", false);
        result.put("status", 0);
        result.put("statusText", "");
        result.put("durationMs", 0);
        result.put("assertions", new ArrayList<>());
        result.put("extracts", new ArrayList<>());
        result.put("error", "");
        result.put("bodyPreview", "");
        result.put("contentType", "");
        try {
            Map<String, Object> src = c.get("request") instanceof Map<?, ?> rm ? stringKeyMap(rm) : new LinkedHashMap<>();
            String reqJson = mapper.writeValueAsString(src);
            reqJson = substitute(reqJson, vars);
            Map<String, Object> req = mapper.readValue(reqJson, new TypeReference<Map<String, Object>>() {});
            if (str(req.get("url")).trim().isEmpty()) {
                throw new ApiException("用例未填写请求 URL");
            }
            Map<String, Object> resp = apiRequestService.send(req, false);
            boolean respOk = Boolean.TRUE.equals(resp.get("ok"));
            result.put("ok", respOk);
            result.put("status", resp.get("status"));
            result.put("statusText", str(resp.get("statusText")));
            result.put("durationMs", resp.get("durationMs"));
            result.put("contentType", str(resp.get("contentType")));
            if (!respOk) {
                result.put("error", str(resp.get("error")));
                return result;
            }
            String bodyText = str(resp.get("body"));
            String enc = str(resp.get("bodyEncoding"));
            boolean textBody = !"base64".equalsIgnoreCase(enc);
            String preview = bodyText.length() > 4000 ? bodyText.substring(0, 4000) + "\n…（已截断）" : bodyText;
            result.put("bodyPreview", textBody ? preview : "[二进制响应 " + resp.get("bodySize") + " 字节]");

            Object json = null;
            boolean jsonParsed = false;
            if (textBody) {
                try {
                    json = mapper.readValue(bodyText, Object.class);
                    jsonParsed = true;
                } catch (Exception ignore) {
                    jsonParsed = false;
                }
            }
            List<Map<String, String>> headers = headerList(resp.get("headers"));

            // 断言
            List<Map<String, Object>> assertionResults = new ArrayList<>();
            boolean assertionsOk = true;
            if (c.get("assertions") instanceof List<?> al) {
                for (Object ao : al) {
                    if (!(ao instanceof Map<?, ?> raw)) {
                        continue;
                    }
                    Map<String, Object> ar = evalAssertion(stringKeyMap(raw), resp, bodyText, json, jsonParsed, headers);
                    assertionResults.add(ar);
                    if (!Boolean.TRUE.equals(ar.get("ok"))) {
                        assertionsOk = false;
                    }
                }
            }
            result.put("assertions", assertionResults);
            result.put("ok", assertionsOk);

            // 变量提取
            List<Map<String, Object>> extractResults = new ArrayList<>();
            if (c.get("extracts") instanceof List<?> el) {
                for (Object eo : el) {
                    if (!(eo instanceof Map<?, ?> raw)) {
                        continue;
                    }
                    Map<String, Object> ex = stringKeyMap(raw);
                    String ename = str(ex.get("name")).trim();
                    String path = str(ex.get("path")).trim();
                    if (ename.isEmpty() || path.isEmpty()) {
                        continue;
                    }
                    Map<String, Object> er = new LinkedHashMap<>();
                    er.put("name", ename);
                    er.put("path", path);
                    Object val = jsonParsed ? jsonPath(json, path) : MISSING;
                    if (val == MISSING || val == null) {
                        er.put("ok", false);
                        er.put("message", "未找到字段 " + path);
                        er.put("value", "");
                    } else {
                        String sv = stringifyValue(val);
                        vars.put(ename, sv);
                        er.put("ok", true);
                        er.put("message", ename + " = " + sv);
                        er.put("value", sv);
                    }
                    extractResults.add(er);
                }
            }
            result.put("extracts", extractResults);
        } catch (ApiException e) {
            result.put("error", e.getMessage());
        } catch (Exception e) {
            result.put("error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        return result;
    }

    private Map<String, Object> evalAssertion(Map<String, Object> a, Map<String, Object> resp, String bodyText, Object json, boolean jsonParsed, List<Map<String, String>> headers) {
        Map<String, Object> out = new LinkedHashMap<>();
        String type = str(a.get("type")).trim().toLowerCase(Locale.ROOT);
        String op = str(a.get("op")).trim().toLowerCase(Locale.ROOT);
        String value = str(a.get("value")).trim();
        String path = str(a.get("path")).trim();
        if (type.isEmpty()) {
            type = "status";
        }
        boolean ok = false;
        String label = "";
        String actual = "";
        String expect = "";
        try {
            if ("status".equals(type)) {
                int status = parseInt(resp.get("status"), 0);
                actual = String.valueOf(status);
                expect = value.isEmpty() ? "200" : value;
                if (op.isEmpty()) {
                    op = "eq";
                }
                ok = compareNumber(status, op, expect);
                label = "状态码";
                expect = opSymbol(op) + " " + expect;
            } else if ("jsonpath".equals(type)) {
                if (op.isEmpty()) {
                    op = "eq";
                }
                Object v = jsonParsed ? jsonPath(json, path) : MISSING;
                boolean exists = v != MISSING && v != null;
                actual = exists ? stringifyValue(v) : "(不存在)";
                label = "JSONPath " + (path.isEmpty() ? "?" : path);
                expect = opSymbol(op) + (value.isEmpty() ? "" : " " + value);
                if ("exists".equals(op)) {
                    ok = exists;
                } else if ("eq".equals(op)) {
                    ok = exists && looseEquals(v, value);
                } else if ("ne".equals(op)) {
                    ok = !exists || !looseEquals(v, value);
                } else if ("contains".equals(op)) {
                    ok = exists && actual.contains(value);
                } else if ("gt".equals(op) || "lt".equals(op) || "ge".equals(op) || "le".equals(op)) {
                    ok = exists && compareNumber(parseDouble(actual), op, value);
                }
            } else if ("contains".equals(type)) {
                if (op.isEmpty()) {
                    op = "contains";
                }
                label = "响应包含文本";
                actual = bodyText.length() > 120 ? bodyText.substring(0, 120) + "…" : bodyText;
                expect = ("not_contains".equals(op) || "ne".equals(op) ? "不包含 " : "包含 ") + value;
                boolean has = bodyText.contains(value);
                ok = ("not_contains".equals(op) || "ne".equals(op)) ? !has : has;
            } else if ("time".equals(type)) {
                if (op.isEmpty()) {
                    op = "lt";
                }
                double dur = parseDouble(str(resp.get("durationMs")));
                actual = Math.round(dur) + " ms";
                expect = opSymbol(op) + " " + value + " ms";
                label = "响应时间";
                ok = compareNumber(dur, op, value);
            } else if ("header".equals(type)) {
                if (op.isEmpty()) {
                    op = "contains";
                }
                String target = path.isEmpty() ? value : path;
                String expectVal = path.isEmpty() ? "" : value;
                if (path.isEmpty() && op.equals("contains")) {
                    // value 形式：Header-Name: value
                    int ci = value.indexOf(':');
                    if (ci > 0) {
                        target = value.substring(0, ci).trim();
                        expectVal = value.substring(ci + 1).trim();
                    }
                }
                String got = "";
                boolean found = false;
                for (Map<String, String> h : headers) {
                    if (target.equalsIgnoreCase(str(h.get("name")))) {
                        found = true;
                        got = str(h.get("value"));
                        break;
                    }
                }
                actual = found ? got : "(不存在)";
                label = "响应头 " + target;
                if ("exists".equals(op)) {
                    ok = found;
                    expect = "存在";
                } else if ("eq".equals(op)) {
                    ok = found && got.trim().equals(expectVal);
                    expect = "= " + expectVal;
                } else if ("not_contains".equals(op) || "ne".equals(op)) {
                    ok = !found || !got.contains(expectVal);
                    expect = "不包含 " + expectVal;
                } else {
                    ok = found && got.contains(expectVal);
                    expect = "包含 " + expectVal;
                }
            } else {
                label = "未知断言类型：" + type;
                ok = false;
            }
        } catch (Exception e) {
            ok = false;
            label = label.isEmpty() ? type : label;
            actual = "断言执行失败：" + e.getMessage();
        }
        out.put("type", type);
        out.put("label", label);
        out.put("ok", ok);
        out.put("op", op);
        out.put("actual", actual);
        out.put("expect", expect);
        out.put("message", (ok ? "✓ " : "✗ ") + label + (expect.isEmpty() ? "" : " " + expect) + " · 实际：" + actual);
        return out;
    }

    private static boolean looseEquals(Object v, String expected) {
        if (v == null) {
            return expected == null || expected.isEmpty() || "null".equals(expected);
        }
        if (v instanceof Number) {
            try {
                return parseDouble(String.valueOf(v)) == parseDouble(expected);
            } catch (Exception ignore) {
                return false;
            }
        }
        if (v instanceof Boolean) {
            return String.valueOf(v).equalsIgnoreCase(expected);
        }
        return String.valueOf(v).equals(expected);
    }

    private static boolean compareNumber(double actual, String op, String expected) {
        double exp = parseDouble(expected);
        switch (op) {
            case "ne":
                return actual != exp;
            case "gt":
                return actual > exp;
            case "ge":
                return actual >= exp;
            case "lt":
                return actual < exp;
            case "le":
                return actual <= exp;
            case "eq":
            default:
                return actual == exp;
        }
    }

    private static String opSymbol(String op) {
        switch (op) {
            case "ne":
                return "≠";
            case "gt":
                return ">";
            case "ge":
                return "≥";
            case "lt":
                return "<";
            case "le":
                return "≤";
            case "contains":
                return "包含";
            case "not_contains":
                return "不包含";
            case "exists":
                return "存在";
            default:
                return "=";
        }
    }

    private static double parseDouble(String s) {
        try {
            return Double.parseDouble(String.valueOf(s).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static int parseInt(Object o, int def) {
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static String stringifyValue(Object v) {
        if (v == null) {
            return "null";
        }
        if (v instanceof Map || v instanceof List) {
            try {
                return new ObjectMapper().writeValueAsString(v);
            } catch (Exception ignore) {
                return String.valueOf(v);
            }
        }
        return String.valueOf(v);
    }

    private static List<Map<String, String>> headerList(Object o) {
        List<Map<String, String>> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            for (Object item : l) {
                if (item instanceof Map<?, ?> m) {
                    Map<String, String> hm = new LinkedHashMap<>();
                    hm.put("name", str(m.get("name")));
                    hm.put("value", str(m.get("value")));
                    out.add(hm);
                }
            }
        }
        return out;
    }

    private static String substitute(String json, Map<String, Object> vars) {
        if (vars == null || vars.isEmpty() || json == null) {
            return json;
        }
        Matcher m = VAR_PATTERN.matcher(json);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String key = m.group(1);
            if (vars.containsKey(key)) {
                m.appendReplacement(sb, Matcher.quoteReplacement(jsonEscape(vars.get(key) == null ? "" : String.valueOf(vars.get(key)))));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String jsonEscape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    /** 简化版 JSONPath：支持 data.token、$.data.items[0].id、list[2].name。 */
    public static Object jsonPath(Object root, String path) {
        if (path == null) {
            return MISSING;
        }
        String p = path.trim();
        if (p.startsWith("$")) {
            p = p.substring(1);
        }
        if (p.startsWith(".")) {
            p = p.substring(1);
        }
        if (p.isEmpty()) {
            return root;
        }
        Object cur = root;
        for (String key : pathTokens(p)) {
            if (cur instanceof Map<?, ?> mp) {
                if (!mp.containsKey(key)) {
                    return MISSING;
                }
                cur = mp.get(key);
            } else if (cur instanceof List<?> ls) {
                try {
                    int idx = Integer.parseInt(key);
                    if (idx < 0 || idx >= ls.size()) {
                        return MISSING;
                    }
                    cur = ls.get(idx);
                } catch (Exception e) {
                    return MISSING;
                }
            } else {
                return MISSING;
            }
        }
        return cur;
    }

    private static List<String> pathTokens(String p) {
        List<String> tokens = new ArrayList<>();
        int i = 0;
        while (i < p.length()) {
            char ch = p.charAt(i);
            if (ch == '.') {
                i++;
                continue;
            }
            if (ch == '[') {
                int j = p.indexOf(']', i);
                if (j < 0) {
                    break;
                }
                tokens.add(p.substring(i + 1, j).trim());
                i = j + 1;
            } else {
                int j = i;
                while (j < p.length() && p.charAt(j) != '.' && p.charAt(j) != '[') {
                    j++;
                }
                tokens.add(p.substring(i, j));
                i = j;
            }
        }
        return tokens;
    }

    private static Map<String, Object> stringKeyMap(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            out.put(String.valueOf(e.getKey()), e.getValue());
        }
        return out;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
