package com.opstool.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.opstool.util.ApiException;
import com.opstool.util.AppPaths;
import com.opstool.util.CryptoUtil;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Optional OpenAI-compatible AI assistant. Configuration is local (data/ai.json); API key is encrypted at rest. */
@Service
public class AiService {

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = AppPaths.dataDir();
    private final Path file = dir.resolve("ai.json");
    private final CryptoUtil crypto = new CryptoUtil(dir.resolve("secret.key"));
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private Map<String, Object> cfg = defaultCfg();

    private static Map<String, Object> defaultCfg() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("url", "https://api.openai.com/v1");
        m.put("model", "gpt-4o-mini");
        m.put("apiKeyEnc", "");
        return m;
    }

    @PostConstruct
    public synchronized void load() {
        try {
            if (Files.exists(file)) {
                Map<String, Object> saved = mapper.readValue(Files.readString(file, StandardCharsets.UTF_8), new TypeReference<Map<String, Object>>() {});
                Map<String, Object> m = defaultCfg();
                if (saved != null) m.putAll(saved);
                cfg = m;
            }
        } catch (Exception ignore) { cfg = defaultCfg(); }
    }

    private void persist() {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("ai.json.tmp");
            Files.writeString(tmp, mapper.writeValueAsString(cfg), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new ApiException("保存 AI 配置失败: " + e.getMessage());
        }
    }

    public synchronized Map<String, Object> configView() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("url", str(cfg.get("url")));
        out.put("model", str(cfg.get("model")));
        out.put("hasKey", !str(cfg.get("apiKeyEnc")).isEmpty());
        return out;
    }

    public synchronized Map<String, Object> saveConfig(Map<String, Object> body) {
        String url = str(body.get("url")).trim();
        if (url.isEmpty()) throw new ApiException("请填写 AI 接口地址（OpenAI 兼容 /v1 地址）");
        cfg.put("url", url.replaceAll("/+$", ""));
        cfg.put("model", str(body.get("model")).trim().isEmpty() ? "gpt-4o-mini" : str(body.get("model")).trim());
        String key = str(body.get("apiKey")).trim();
        if (!key.isEmpty()) cfg.put("apiKeyEnc", crypto.encrypt(key));
        persist();
        return configView();
    }

    public Map<String, Object> chat(Map<String, Object> body) {
        String url;
        String model;
        String key;
        synchronized (this) {
            url = str(cfg.get("url")).trim();
            model = str(cfg.get("model")).trim();
            String enc = str(cfg.get("apiKeyEnc"));
            if (url.isEmpty() || enc.isEmpty()) throw new ApiException("请先在设置中配置 AI 接口地址和 API Key");
            try { key = crypto.decrypt(enc); } catch (Exception e) { throw new ApiException("AI API Key 解密失败，请重新保存配置"); }
        }
        String prompt = str(body.get("prompt")).trim();
        if (prompt.isEmpty()) throw new ApiException("请输入问题或内容");
        String system = str(body.get("system")).trim();
        if (system.isEmpty()) system = "你是 OpsTool 的开发运维助手，请用简洁准确的中文回答，SQL/命令请放在代码块中。";
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> sys = new LinkedHashMap<>();
        sys.put("role", "system");
        sys.put("content", system);
        messages.add(sys);
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", prompt);
        messages.add(user);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("messages", messages);
        payload.put("temperature", 0.2);
        try {
            String endpoint = url.endsWith("/chat/completions") ? url : url + "/chat/completions";
            String json = mapper.writeValueAsString(payload);
            HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(90))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + key)
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                String bodyTxt = res.body() == null ? "" : res.body();
                if (bodyTxt.length() > 400) bodyTxt = bodyTxt.substring(0, 400) + "…";
                throw new ApiException("AI 接口调用失败 (" + res.statusCode() + "): " + bodyTxt);
            }
            Map<String, Object> parsed = mapper.readValue(res.body(), new TypeReference<Map<String, Object>>() {});
            String content = "";
            if (parsed.get("choices") instanceof List<?> choices && !choices.isEmpty() && choices.get(0) instanceof Map<?, ?> cm) {
                Object msg = cm.get("message");
                if (msg instanceof Map<?, ?> mm) content = str(mm.get("content"));
                if (content.isEmpty()) content = str(cm.get("text"));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("content", content);
            out.put("model", model);
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("AI 请求失败: " + e.getMessage());
        }
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
}
