package com.opstool.web;

import com.jcraft.jsch.Session;
import com.opstool.model.ConnectionConfig;
import com.opstool.model.ConnectionInput;
import com.opstool.model.ConnectionView;
import com.opstool.service.MysqlService;
import com.opstool.service.RedisService;
import com.opstool.service.SshService;
import com.opstool.store.ConnectionStore;
import com.opstool.util.ApiException;
import com.opstool.util.Errs;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/connections")
public class ConnectionController {

    private final ConnectionStore store;
    private final SshService sshService;
    private final MysqlService mysqlService;
    private final RedisService redisService;

    public ConnectionController(ConnectionStore store, SshService sshService,
                                MysqlService mysqlService, RedisService redisService) {
        this.store = store;
        this.sshService = sshService;
        this.mysqlService = mysqlService;
        this.redisService = redisService;
    }

    @GetMapping
    public List<ConnectionView> list() {
        return store.listViews();
    }

    @PostMapping
    public ConnectionView create(@RequestBody ConnectionInput input) {
        ConnectionConfig c = store.create(input);
        return ConnectionView.from(c, store.tunnelName(c.sshTunnelId));
    }

    @PutMapping("/{id}")
    public ConnectionView update(@PathVariable String id, @RequestBody ConnectionInput input) {
        ConnectionConfig c = store.update(id, input);
        mysqlService.evictConnection(id);
        return ConnectionView.from(c, store.tunnelName(c.sshTunnelId));
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        sshService.closeTunnelsFor(id);
        mysqlService.evictConnection(id);
        store.delete(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    @PostMapping("/{id}/test")
    public Map<String, Object> test(@PathVariable String id) {
        ConnectionConfig c = store.get(id);
        if (c == null) {
            throw new ApiException("连接不存在");
        }
        String message;
        switch (c.type) {
            case "SSH" -> {
                Session s = null;
                try {
                    s = sshService.openSession(c);
                    message = "SSH 连接成功 · " + s.getServerVersion();
                } catch (Exception e) {
                    throw new ApiException("SSH 连接失败: " + Errs.message(e));
                } finally {
                    if (s != null) {
                        s.disconnect();
                    }
                }
            }
            case "MYSQL" -> message = String.valueOf(mysqlService.test(id).get("message"));
            case "REDIS" -> message = String.valueOf(redisService.test(id).get("message"));
            default -> throw new ApiException("不支持的连接类型: " + c.type);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("message", message);
        return out;
    }
}
