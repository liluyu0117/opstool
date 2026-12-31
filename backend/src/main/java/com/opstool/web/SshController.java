package com.opstool.web;

import com.opstool.service.SshAdminService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/ssh")
public class SshController {

    private final SshAdminService sshAdmin;

    public SshController(SshAdminService sshAdmin) {
        this.sshAdmin = sshAdmin;
    }

    @GetMapping("/monitor")
    public Map<String, Object> monitor(@RequestParam String connId) {
        return sshAdmin.monitor(connId);
    }

    @GetMapping("/system-info")
    public Map<String, Object> systemInfo(@RequestParam String connId) {
        return sshAdmin.systemInfo(connId);
    }

    @GetMapping("/processes")
    public List<Map<String, Object>> processes(@RequestParam String connId, @RequestParam(required = false) String q) {
        return sshAdmin.processes(connId, q);
    }

    @PostMapping("/kill")
    public Map<String, Object> kill(@RequestBody Map<String, Object> body) {
        return sshAdmin.killProcess(str(body.get("connId")), str(body.get("pid")), str(body.get("signal")));
    }

    @GetMapping("/ports")
    public Map<String, Object> ports(@RequestParam String connId) {
        return sshAdmin.ports(connId);
    }

    @PostMapping("/exec")
    public Map<String, Object> exec(@RequestBody Map<String, Object> body) {
        SshAdminService.ExecResult r = sshAdmin.execResult(str(body.get("connId")), str(body.get("command")), 30000);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", r.exitCode == 0);
        out.put("stdout", r.stdout);
        out.put("stderr", r.stderr);
        out.put("exitCode", r.exitCode);
        return out;
    }

    @PostMapping("/batch-exec")
    public Map<String, Object> batchExec(@RequestBody Map<String, Object> body) {
        List<String> ids = new ArrayList<>();
        if (body.get("connIds") instanceof List<?> l) {
            for (Object o : l) if (o != null) ids.add(String.valueOf(o));
        }
        int timeout = 30;
        try { timeout = Math.max(1, Math.min(300, Integer.parseInt(str(body.get("timeoutSec"))))); } catch (Exception ignore) { /* default */ }
        return sshAdmin.batchExec(ids, str(body.get("command")), timeout);
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    @GetMapping("/tunnels")
    public List<Map<String, Object>> tunnels() {
        return sshAdmin.listTunnels();
    }

    @PostMapping("/tunnels")
    public Map<String, Object> createTunnel(@RequestBody Map<String, Object> body) {
        return sshAdmin.createTunnel(body);
    }

    @DeleteMapping("/tunnels/{id}")
    public Map<String, Object> deleteTunnel(@PathVariable String id) {
        sshAdmin.stopTunnel(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

}
