package com.opstool.web;

import com.opstool.model.DockerConnectionConfig;
import com.opstool.service.DockerService;
import com.opstool.service.SshService;
import com.opstool.store.DockerStore;
import com.opstool.util.ApiException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/docker")
public class DockerController {

    private final DockerStore dockerStore;
    private final DockerService dockerService;
    private final SshService sshService;

    public DockerController(DockerStore dockerStore, DockerService dockerService, SshService sshService) {
        this.dockerStore = dockerStore;
        this.dockerService = dockerService;
        this.sshService = sshService;
    }

    @GetMapping("/connections")
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (DockerConnectionConfig c : dockerStore.list()) {
            out.add(view(c));
        }
        return out;
    }

    @PostMapping("/connections")
    public Map<String, Object> create(@RequestBody Map<String, Object> body) {
        return view(dockerStore.save(null, body));
    }

    @PutMapping("/connections/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody Map<String, Object> body) {
        return view(dockerStore.save(id, body));
    }

    @DeleteMapping("/connections/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        dockerStore.delete(id);
        sshService.closeTunnelsFor("docker:" + id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    @PostMapping("/connections/{id}/test")
    public Map<String, Object> test(@PathVariable String id) {
        DockerConnectionConfig c = require(id);
        Map<String, Object> res = dockerService.test(c);
        res.put("ok", true);
        return res;
    }

    @GetMapping("/connections/{id}/containers")
    public List<Map<String, Object>> containers(@PathVariable String id) {
        return dockerService.containers(require(id));
    }

    @GetMapping("/connections/{id}/images")
    public List<Map<String, Object>> images(@PathVariable String id) {
        return dockerService.images(require(id));
    }

    @GetMapping("/connections/{id}/volumes")
    public List<Map<String, Object>> volumes(@PathVariable String id) {
        return dockerService.volumes(require(id));
    }

    @GetMapping("/connections/{id}/networks")
    public List<Map<String, Object>> networks(@PathVariable String id) {
        return dockerService.networks(require(id));
    }

    @GetMapping("/connections/{id}/containers/{cid}/logs")
    public Map<String, Object> containerLogs(@PathVariable String id,
                                             @PathVariable String cid,
                                             @RequestParam(defaultValue = "300") int tail) {
        return dockerService.containerLogs(require(id), cid, tail);
    }

    @PostMapping("/connections/{id}/containers/{cid}/{action}")
    public Map<String, Object> containerAction(@PathVariable String id,
                                               @PathVariable String cid,
                                               @PathVariable String action) {
        dockerService.containerAction(require(id), cid, action);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    private DockerConnectionConfig require(String id) {
        DockerConnectionConfig c = dockerStore.get(id);
        if (c == null) {
            throw new ApiException("Docker 连接不存在");
        }
        return c;
    }

    private static Map<String, Object> view(DockerConnectionConfig c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.id);
        m.put("name", c.name);
        m.put("mode", c.mode);
        m.put("host", c.host);
        m.put("port", c.port);
        m.put("socketPath", c.socketPath);
        m.put("sshTunnelId", c.sshTunnelId);
        m.put("endpoint", "socket".equals(c.mode) ? "unix://" + c.socketPath
                : "ssh".equals(c.mode) ? "ssh://" + c.sshTunnelId
                : "tcp://" + c.host + ":" + c.port);
        m.put("createdAt", c.createdAt);
        return m;
    }
}
