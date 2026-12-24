package com.opstool.service;

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.SftpException;
import com.opstool.model.ConnectionConfig;
import com.opstool.store.ConnectionStore;
import com.opstool.util.ApiException;
import com.opstool.util.Errs;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Vector;

@Service
public class SftpService {

    private final ConnectionStore store;
    private final SshService sshService;

    public SftpService(ConnectionStore store, SshService sshService) {
        this.store = store;
        this.sshService = sshService;
    }

    private ConnectionConfig sshConn(String connId) {
        ConnectionConfig c = store.get(connId);
        if (c == null) {
            throw new ApiException("连接不存在");
        }
        if (!"SSH".equals(c.type)) {
            throw new ApiException("SFTP 需要选择 SSH 连接");
        }
        return c;
    }

    private interface SftpAction<T> {
        T run(ChannelSftp sftp) throws Exception;
    }

    private <T> T withSftp(String connId, SftpAction<T> action) {
        Session session = null;
        ChannelSftp sftp = null;
        try {
            session = sshService.openSession(sshConn(connId));
            sftp = (ChannelSftp) session.openChannel("sftp");
            sftp.connect(8000);
            return action.run(sftp);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("SFTP 操作失败: " + Errs.message(e));
        } finally {
            if (sftp != null) {
                sftp.disconnect();
            }
            if (session != null) {
                session.disconnect();
            }
        }
    }

    public Map<String, Object> list(String connId, String path) {
        return withSftp(connId, sftp -> {
            String home = sftp.getHome();
            String target = (path == null || path.isBlank()) ? home : path;
            String real = sftp.realpath(target);
            SftpATTRS attrs = sftp.stat(real);
            if (!attrs.isDir()) {
                throw new ApiException("不是目录: " + real);
            }
            Vector<ChannelSftp.LsEntry> entries = sftp.ls(real);
            List<Map<String, Object>> items = new ArrayList<>();
            for (ChannelSftp.LsEntry entry : entries) {
                String name = entry.getFilename();
                if (".".equals(name) || "..".equals(name)) {
                    continue;
                }
                SftpATTRS a = entry.getAttrs();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", name);
                item.put("path", join(real, name));
                item.put("dir", a.isDir());
                item.put("size", a.getSize());
                item.put("modified", a.getMTime() * 1000L);
                item.put("permissions", perms(a));
                items.add(item);
            }
            items.sort(Comparator.comparing((Map<String, Object> m) -> !(Boolean) m.get("dir"))
                    .thenComparing(m -> ((String) m.get("name")).toLowerCase()));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("path", real);
            out.put("parent", parent(real));
            out.put("home", home);
            out.put("entries", items);
            return out;
        });
    }

    public void mkdir(String connId, String path) {
        withSftp(connId, sftp -> {
            sftp.mkdir(path);
            return null;
        });
    }

    public void rename(String connId, String from, String to) {
        withSftp(connId, sftp -> {
            sftp.rename(from, to);
            return null;
        });
    }

    public void delete(String connId, String path) {
        withSftp(connId, sftp -> {
            SftpATTRS attrs = sftp.stat(path);
            if (attrs.isDir()) {
                sftp.rmdir(path);
            } else {
                sftp.rm(path);
            }
            return null;
        });
    }

    public void upload(String connId, String dir, MultipartFile file) {
        String filename = Paths.get(file.getOriginalFilename() == null ? "upload.bin" : file.getOriginalFilename())
                .getFileName().toString();
        withSftp(connId, sftp -> {
            String dest = join(dir, filename);
            try {
                sftp.put(file.getInputStream(), dest, ChannelSftp.OVERWRITE);
            } catch (SftpException e) {
                throw new ApiException("上传失败: " + Errs.message(e));
            }
            return null;
        });
    }

    public byte[] download(String connId, String path) {
        return withSftp(connId, sftp -> {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            sftp.get(path, bos);
            return bos.toByteArray();
        });
    }

    public String filename(String path) {
        int idx = path.lastIndexOf('/');
        return idx >= 0 ? path.substring(idx + 1) : path;
    }

    private static String join(String dir, String name) {
        if (dir.endsWith("/")) {
            return dir + name;
        }
        return dir + "/" + name;
    }

    private static String parent(String path) {
        if (path == null || path.equals("/") || path.isEmpty()) {
            return "/";
        }
        String p = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        int idx = p.lastIndexOf('/');
        return idx <= 0 ? "/" : p.substring(0, idx);
    }

    private static String perms(SftpATTRS a) {
        int p = a.getPermissions();
        StringBuilder sb = new StringBuilder();
        sb.append(a.isDir() ? 'd' : a.isLink() ? 'l' : '-');
        sb.append((p & 0400) != 0 ? 'r' : '-');
        sb.append((p & 0200) != 0 ? 'w' : '-');
        sb.append((p & 0100) != 0 ? 'x' : '-');
        sb.append((p & 0040) != 0 ? 'r' : '-');
        sb.append((p & 0020) != 0 ? 'w' : '-');
        sb.append((p & 0010) != 0 ? 'x' : '-');
        sb.append((p & 0004) != 0 ? 'r' : '-');
        sb.append((p & 0002) != 0 ? 'w' : '-');
        sb.append((p & 0001) != 0 ? 'x' : '-');
        return sb.toString();
    }
}
