package com.opstool.web;

import com.opstool.service.CaptureService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/capture")
public class CaptureController {

    private final CaptureService captureService;

    public CaptureController(CaptureService captureService) {
        this.captureService = captureService;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return captureService.status();
    }

    @PostMapping("/start")
    public Map<String, Object> start(@RequestBody(required = false) Map<String, Object> body) {
        Integer port = null;
        if (body != null && body.get("port") != null) {
            try {
                port = Integer.parseInt(String.valueOf(body.get("port")).trim());
            } catch (Exception ignore) {
                port = null;
            }
        }
        return captureService.start(port);
    }

    @PostMapping("/stop")
    public Map<String, Object> stop() {
        return captureService.stop();
    }

    @GetMapping("/requests")
    public Map<String, Object> requests() {
        return captureService.listRequests();
    }

    @GetMapping("/requests/{id}")
    public Map<String, Object> request(@PathVariable String id) {
        return captureService.getRequest(id);
    }

    @DeleteMapping("/requests")
    public Map<String, Object> clear() {
        return captureService.clearRequests();
    }

    @GetMapping("/export/har")
    public Map<String, Object> exportHar() {
        return captureService.exportHar();
    }

    @PostMapping("/system-proxy")
    public Map<String, Object> systemProxy(@RequestBody Map<String, Object> body) {
        boolean enable = Boolean.TRUE.equals(body.get("enable")) || "true".equalsIgnoreCase(String.valueOf(body.get("enable")));
        return captureService.setSystemProxy(enable);
    }

    /** Download the local root CA certificate (.cer / DER). */
    @GetMapping("/ca")
    public ResponseEntity<byte[]> ca(@RequestParam(required = false, defaultValue = "cer") String format) {
        if ("pem".equalsIgnoreCase(format)) {
            byte[] body = captureService.caPem().getBytes(StandardCharsets.UTF_8);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"OpsTool-Capture-CA.pem\"")
                    .contentType(MediaType.parseMediaType("application/x-pem-file"))
                    .body(body);
        }
        byte[] body = captureService.caDer();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"OpsTool-Capture-CA.cer\"")
                .contentType(MediaType.parseMediaType("application/x-x509-ca-cert"))
                .body(body);
    }

    /** CA info for the certificate modal. */
    @GetMapping("/ca/info")
    public Map<String, Object> caInfo() {
        Map<String, Object> st = captureService.status();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", st.get("caPath"));
        out.put("fingerprint", st.get("caFingerprint"));
        out.put("trusted", st.get("caTrusted"));
        out.put("os", st.get("os"));
        out.put("pemUrl", "/api/capture/ca?format=pem");
        out.put("cerUrl", "/api/capture/ca?format=cer");
        return out;
    }

    /** One-click trust the local CA in the current user's root store (Windows). */
    @PostMapping("/ca/trust")
    public Map<String, Object> trustCa() {
        return captureService.trustCa();
    }
}
