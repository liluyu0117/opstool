package com.opstool.web;

import com.opstool.service.RedisService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/redis")
public class RedisController {

    private final RedisService redisService;

    public RedisController(RedisService redisService) {
        this.redisService = redisService;
    }

    @GetMapping("/info")
    public Map<String, Object> info(@RequestParam String connId, @RequestParam(required = false) Integer db) {
        return redisService.info(connId, db);
    }

    @GetMapping("/scan")
    public Map<String, Object> scan(@RequestParam String connId,
                                    @RequestParam(required = false) String pattern,
                                    @RequestParam(required = false) String cursor,
                                    @RequestParam(defaultValue = "200") int limit,
                                    @RequestParam(required = false) Integer db,
                                    @RequestParam(required = false) String type,
                                    @RequestParam(defaultValue = "false") boolean ttlOnly) {
        return redisService.scan(connId, pattern, cursor, limit, db, type, ttlOnly);
    }

    @GetMapping("/key")
    public Map<String, Object> detail(@RequestParam String connId, @RequestParam String key, @RequestParam(required = false) Integer db) {
        return redisService.detail(connId, key, db);
    }

    @PostMapping("/string")
    public Map<String, Object> setString(@RequestBody Map<String, String> body) {
        redisService.setString(body.get("connId"), body.get("key"), body.get("value"), parseInt(body.get("db")));
        return ok();
    }

    @PostMapping("/delete")
    public Map<String, Object> delete(@RequestBody Map<String, String> body) {
        redisService.delete(body.get("connId"), body.get("key"), parseInt(body.get("db")));
        return ok();
    }

    @PostMapping("/rename")
    public Map<String, Object> rename(@RequestBody Map<String, Object> body) {
        redisService.renameKey(str(body.get("connId")), str(body.get("key")), str(body.get("newKey")), parseInt(str(body.get("db"))));
        return ok();
    }

    @PostMapping("/expire")
    public Map<String, Object> expire(@RequestBody Map<String, Object> body) {
        long ttl;
        try {
            ttl = Long.parseLong(str(body.get("ttl")).trim());
        } catch (Exception e) {
            throw new com.opstool.util.ApiException("TTL 必须是整数（秒）");
        }
        Map<String, Object> out = ok();
        out.put("ttl", redisService.setExpire(str(body.get("connId")), str(body.get("key")), ttl, parseInt(str(body.get("db")))));
        return out;
    }

    @PostMapping("/create")
    @SuppressWarnings("unchecked")
    public Map<String, Object> create(@RequestBody Map<String, Object> body) {
        long ttl = 0;
        try {
            String t = str(body.get("ttl"));
            if (!t.isBlank()) {
                ttl = Long.parseLong(t.trim());
            }
        } catch (Exception e) {
            throw new com.opstool.util.ApiException("TTL 必须是整数（秒）");
        }
        redisService.createKey(str(body.get("connId")), str(body.get("key")), str(body.get("type")),
                str(body.get("value")), str(body.get("field")), str(body.get("score")), ttl, parseInt(str(body.get("db"))));
        return ok();
    }

    @PostMapping("/hash/save")
    @SuppressWarnings("unchecked")
    public Map<String, Object> saveHash(@RequestBody Map<String, Object> body) {
        redisService.saveHash(str(body.get("connId")), str(body.get("key")),
                (java.util.List<Map<String, Object>>) body.get("set"), (java.util.List<String>) body.get("del"), parseInt(str(body.get("db"))));
        return ok();
    }

    @PostMapping("/list/op")
    public Map<String, Object> listOp(@RequestBody Map<String, Object> body) {
        long index = -1;
        try {
            String ix = str(body.get("index"));
            if (!ix.isBlank()) {
                index = Long.parseLong(ix.trim());
            }
        } catch (Exception e) {
            throw new com.opstool.util.ApiException("列表索引无效");
        }
        redisService.listOp(str(body.get("connId")), str(body.get("key")), str(body.get("op")), index,
                str(body.get("value")), str(body.get("side")), parseInt(str(body.get("db"))));
        return ok();
    }

    @PostMapping("/set/save")
    @SuppressWarnings("unchecked")
    public Map<String, Object> saveSet(@RequestBody Map<String, Object> body) {
        redisService.saveSet(str(body.get("connId")), str(body.get("key")),
                (java.util.List<String>) body.get("add"), (java.util.List<String>) body.get("del"), parseInt(str(body.get("db"))));
        return ok();
    }

    @PostMapping("/json/save")
    public Map<String, Object> saveJson(@RequestBody Map<String, Object> body) {
        redisService.saveJson(str(body.get("connId")), str(body.get("key")), str(body.get("value")), parseInt(str(body.get("db"))));
        return ok();
    }

    @PostMapping("/stream/add")
    @SuppressWarnings("unchecked")
    public Map<String, Object> streamAdd(@RequestBody Map<String, Object> body) {
        redisService.streamAdd(str(body.get("connId")), str(body.get("key")),
                (java.util.List<Map<String, Object>>) body.get("fields"), parseInt(str(body.get("db"))));
        return ok();
    }

    @PostMapping("/stream/del")
    @SuppressWarnings("unchecked")
    public Map<String, Object> streamDel(@RequestBody Map<String, Object> body) {
        redisService.streamDel(str(body.get("connId")), str(body.get("key")),
                (java.util.List<String>) body.get("ids"), parseInt(str(body.get("db"))));
        return ok();
    }

    @PostMapping("/zset/save")
    @SuppressWarnings("unchecked")
    public Map<String, Object> saveZset(@RequestBody Map<String, Object> body) {
        redisService.saveZset(str(body.get("connId")), str(body.get("key")),
                (java.util.List<Map<String, Object>>) body.get("add"), (java.util.List<String>) body.get("del"), parseInt(str(body.get("db"))));
        return ok();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    @GetMapping("/slowlog")
    public Map<String, Object> slowlog(@RequestParam String connId, @RequestParam(defaultValue = "20") int count) {
        return redisService.slowLog(connId, count);
    }

    @GetMapping("/cluster")
    public Map<String, Object> cluster(@RequestParam String connId) {
        return redisService.clusterStatus(connId);
    }

    @GetMapping("/bigkeys")
    public Map<String, Object> bigkeys(@RequestParam String connId, @RequestParam(required = false) Integer db, @RequestParam(defaultValue = "10") int count) {
        return redisService.bigKeys(connId, db, count);
    }

    @PostMapping("/batch-delete")
    public Map<String, Object> batchDelete(@RequestBody Map<String, Object> body) {
        java.util.List<String> keys = new java.util.ArrayList<>();
        if (body.get("keys") instanceof java.util.List<?> l) {
            for (Object o : l) {
                if (o != null) {
                    keys.add(String.valueOf(o));
                }
            }
        }
        Integer db = body.get("db") == null || String.valueOf(body.get("db")).isEmpty() ? null : parseInt(String.valueOf(body.get("db")));
        return redisService.batchDelete(str(body.get("connId")), keys, db);
    }

    @PostMapping("/command")
    public Map<String, Object> command(@RequestBody Map<String, Object> body) {
        return redisService.command(str(body.get("connId")), str(body.get("command")), parseInt(str(body.get("db"))));
    }

    private static Integer parseInt(String v) {
        try {
            return v == null || v.isBlank() ? null : Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Map<String, Object> ok() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    @GetMapping("/collection")
    public Map<String, Object> collection(@RequestParam String connId, @RequestParam String key,
                                          @RequestParam(required = false) Integer db,
                                          @RequestParam(required = false) String type,
                                          @RequestParam(required = false) String cursor,
                                          @RequestParam(required = false) String search,
                                          @RequestParam(defaultValue = "100") int limit) {
        return redisService.collectionPage(connId, key, db, type, cursor, search, limit);
    }

    @GetMapping("/memory")
    public Map<String, Object> memory(@RequestParam String connId, @RequestParam String key, @RequestParam(required = false) Integer db) {
        return redisService.keyMemory(connId, key, db);
    }

    @PostMapping("/export-keys")
    @SuppressWarnings("unchecked")
    public Map<String, Object> exportKeys(@RequestBody Map<String, Object> body) {
        java.util.List<String> keys = new java.util.ArrayList<>();
        if (body.get("keys") instanceof java.util.List<?> l) for (Object o : l) if (o != null) keys.add(String.valueOf(o));
        Integer db = body.get("db") == null || String.valueOf(body.get("db")).isEmpty() ? null : parseInt(String.valueOf(body.get("db")));
        return redisService.exportKeys(str(body.get("connId")), db, keys);
    }

    @PostMapping("/import-keys")
    @SuppressWarnings("unchecked")
    public Map<String, Object> importKeys(@RequestBody Map<String, Object> body) {
        java.util.List<Map<String, Object>> items = new java.util.ArrayList<>();
        if (body.get("items") instanceof java.util.List<?> l) {
            for (Object o : l) if (o instanceof Map<?, ?> m) {
                Map<String, Object> mm = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : m.entrySet()) mm.put(String.valueOf(e.getKey()), e.getValue());
                items.add(mm);
            }
        }
        Integer db = body.get("db") == null || String.valueOf(body.get("db")).isEmpty() ? null : parseInt(String.valueOf(body.get("db")));
        boolean overwrite = Boolean.TRUE.equals(body.get("overwrite"));
        return redisService.importKeys(str(body.get("connId")), db, items, overwrite);
    }

    @PostMapping("/pubsub/start")
    @SuppressWarnings("unchecked")
    public Map<String, Object> pubsubStart(@RequestBody Map<String, Object> body) {
        java.util.List<String> channels = new java.util.ArrayList<>();
        java.util.List<String> patterns = new java.util.ArrayList<>();
        if (body.get("channels") instanceof java.util.List<?> l) for (Object o : l) if (o != null) channels.add(String.valueOf(o));
        if (body.get("patterns") instanceof java.util.List<?> l) for (Object o : l) if (o != null) patterns.add(String.valueOf(o));
        return redisService.pubsubStart(str(body.get("connId")), channels, patterns);
    }

    @GetMapping("/pubsub/status")
    public Map<String, Object> pubsubStatus(@RequestParam String connId) {
        return redisService.pubsubStatus(connId);
    }

    @PostMapping("/pubsub/stop")
    public Map<String, Object> pubsubStop(@RequestBody Map<String, Object> body) {
        return redisService.pubsubStop(str(body.get("connId")));
    }

    @PostMapping("/pubsub/publish")
    public Map<String, Object> pubsubPublish(@RequestBody Map<String, Object> body) {
        Integer db = body.get("db") == null || String.valueOf(body.get("db")).isEmpty() ? null : parseInt(String.valueOf(body.get("db")));
        return redisService.pubsubPublish(str(body.get("connId")), db, str(body.get("channel")), str(body.get("message")));
    }

    @PostMapping("/monitor/start")
    public Map<String, Object> monitorStart(@RequestBody Map<String, Object> body) {
        return redisService.monitorStart(str(body.get("connId")));
    }

    @GetMapping("/monitor/poll")
    public Map<String, Object> monitorPoll(@RequestParam String connId, @RequestParam(defaultValue = "0") long since) {
        return redisService.monitorPoll(connId, since);
    }

    @PostMapping("/monitor/stop")
    public Map<String, Object> monitorStop(@RequestBody Map<String, Object> body) {
        return redisService.monitorStop(str(body.get("connId")));
    }

}
