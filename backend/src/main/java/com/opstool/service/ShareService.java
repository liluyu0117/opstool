package com.opstool.service;

import com.opstool.model.ConnectionConfig;
import com.opstool.model.ConnectionInput;
import com.opstool.model.ConnectionView;
import com.opstool.store.ConnectionStore;
import com.opstool.store.ShareStore;
import com.opstool.util.ApiException;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class ShareService {

    private static final String CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RND = new SecureRandom();

    private final ShareStore shareStore;
    private final ConnectionStore connectionStore;

    public ShareService(ShareStore shareStore, ConnectionStore connectionStore) {
        this.shareStore = shareStore;
        this.connectionStore = connectionStore;
    }

    public synchronized Map<String, Object> create(Map<String, Object> body) {
        String connId = str(body.get("connId"));
        ConnectionConfig c = connectionStore.get(connId);
        if (c == null) {
            throw new ApiException("连接不存在");
        }
        String perm = str(body.get("perm"));
        if (perm.isEmpty()) {
            perm = "use";
        }
        if (!perm.equals("use") && !perm.equals("readonly") && !perm.equals("edit")) {
            throw new ApiException("不支持的分享权限");
        }
        boolean includePassword = Boolean.TRUE.equals(body.get("includePassword"));
        int expireDays = 0;
        try {
            Object e = body.get("expireDays");
            if (e != null) {
                expireDays = Integer.parseInt(String.valueOf(e));
            }
        } catch (Exception ignored) {
        }
        ShareStore.ShareRecord r = new ShareStore.ShareRecord();
        r.id = UUID.randomUUID().toString();
        r.code = generateCode();
        r.connId = c.id;
        r.name = c.name;
        r.type = c.type;
        r.host = c.host;
        r.port = c.port;
        r.username = c.username;
        r.passwordEnc = includePassword ? c.passwordEnc : "";
        r.database = c.database;
        r.sshTunnelId = c.sshTunnelId;
        r.perm = perm;
        r.includePassword = includePassword;
        r.expiresAt = expireDays > 0 ? System.currentTimeMillis() + expireDays * 86400_000L : 0;
        r.note = str(body.get("note"));
        r.createdAt = System.currentTimeMillis();
        shareStore.data.shares.add(r);
        shareStore.persist();
        return shareView(r);
    }

    public synchronized Map<String, Object> overview() {
        List<Map<String, Object>> mine = new ArrayList<>();
        for (ShareStore.ShareRecord r : shareStore.data.shares) {
            mine.add(shareView(r));
        }
        List<Map<String, Object>> imported = new ArrayList<>();
        for (ShareStore.ImportedRecord r : shareStore.data.imported) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.id);
            m.put("code", r.code);
            m.put("name", r.name);
            m.put("type", r.type);
            m.put("host", r.host);
            m.put("port", r.port);
            m.put("username", r.username);
            m.put("perm", r.perm);
            m.put("note", r.note);
            m.put("connectionId", r.connectionId);
            m.put("importedAt", r.importedAt);
            imported.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mine", mine);
        out.put("imported", imported);
        return out;
    }

    public synchronized void revoke(String id) {
        for (ShareStore.ShareRecord r : shareStore.data.shares) {
            if (r.id.equals(id)) {
                r.revoked = true;
                shareStore.persist();
                return;
            }
        }
        throw new ApiException("分享不存在");
    }

    public synchronized Map<String, Object> importCode(Map<String, Object> body) {
        String code = str(body.get("code")).trim().toUpperCase();
        if (code.isEmpty()) {
            throw new ApiException("请粘贴分享码");
        }
        ShareStore.ShareRecord r = null;
        for (ShareStore.ShareRecord x : shareStore.data.shares) {
            if (x.code.equalsIgnoreCase(code)) {
                r = x;
                break;
            }
        }
        if (r == null) {
            throw new ApiException("分享码不存在或已被撤销");
        }
        if (r.revoked) {
            throw new ApiException("该分享已被撤销");
        }
        if (r.expiresAt > 0 && System.currentTimeMillis() > r.expiresAt) {
            throw new ApiException("该分享已过期");
        }
        ConnectionInput in = new ConnectionInput();
        in.name = r.name;
        in.type = r.type;
        in.host = r.host;
        in.port = r.port;
        in.username = r.username;
        in.password = r.includePassword ? connectionStore.decryptPassword(r.passwordEnc) : "";
        in.database = r.database;
        in.sshTunnelId = r.sshTunnelId;
        ConnectionConfig created = connectionStore.create(in);
        r.usedCount++;

        ShareStore.ImportedRecord imp = new ShareStore.ImportedRecord();
        imp.id = UUID.randomUUID().toString();
        imp.code = r.code;
        imp.name = r.name;
        imp.type = r.type;
        imp.host = r.host;
        imp.port = r.port;
        imp.username = r.username;
        imp.perm = r.perm;
        imp.note = r.note;
        imp.connectionId = created.id;
        imp.importedAt = System.currentTimeMillis();
        shareStore.data.imported.add(imp);
        shareStore.persist();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("message", "已导入连接「" + r.name + "」");
        out.put("connectionId", created.id);
        return out;
    }

    private static Map<String, Object> shareView(ShareStore.ShareRecord r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id);
        m.put("code", r.code);
        m.put("name", r.name);
        m.put("type", r.type);
        m.put("host", r.host);
        m.put("port", r.port);
        m.put("username", r.username);
        m.put("perm", r.perm);
        m.put("includePassword", r.includePassword);
        m.put("expiresAt", r.expiresAt);
        m.put("revoked", r.revoked);
        m.put("usedCount", r.usedCount);
        m.put("note", r.note);
        m.put("createdAt", r.createdAt);
        m.put("expired", r.expiresAt > 0 && System.currentTimeMillis() > r.expiresAt);
        return m;
    }

    private static String generateCode() {
        StringBuilder sb = new StringBuilder("OPS-SHARE-");
        for (int g = 0; g < 4; g++) {
            if (g > 0) {
                sb.append('-');
            }
            for (int i = 0; i < 4; i++) {
                sb.append(CODE_CHARS.charAt(RND.nextInt(CODE_CHARS.length())));
            }
        }
        return sb.toString();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
