package com.opstool.web;

import com.opstool.service.SftpService;
import com.opstool.util.ApiException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/sftp")
public class SftpController {

    private final SftpService sftpService;

    public SftpController(SftpService sftpService) {
        this.sftpService = sftpService;
    }

    @GetMapping("/list")
    public Map<String, Object> list(@RequestParam String connId,
                                    @RequestParam(required = false) String path) {
        return sftpService.list(connId, path);
    }

    @PostMapping("/mkdir")
    public Map<String, Object> mkdir(@RequestBody Map<String, String> body) {
        sftpService.mkdir(body.get("connId"), body.get("path"));
        return ok();
    }

    @PostMapping("/rename")
    public Map<String, Object> rename(@RequestBody Map<String, String> body) {
        sftpService.rename(body.get("connId"), body.get("from"), body.get("to"));
        return ok();
    }

    @PostMapping("/delete")
    public Map<String, Object> delete(@RequestBody Map<String, String> body) {
        sftpService.delete(body.get("connId"), body.get("path"));
        return ok();
    }

    @PostMapping("/upload")
    public Map<String, Object> upload(@RequestParam String connId,
                                      @RequestParam String path,
                                      @RequestParam("file") MultipartFile file) {
        sftpService.upload(connId, path, file);
        return ok();
    }

    @GetMapping("/download")
    public ResponseEntity<byte[]> download(@RequestParam String connId,
                                           @RequestParam String path) {
        if (path == null || path.isEmpty()) {
            throw new ApiException("文件路径不能为空");
        }
        byte[] data = sftpService.download(connId, path);
        String filename = sftpService.filename(path);
        String encoded = URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .body(data);
    }

    @GetMapping("/read")
    public Map<String, Object> readText(@RequestParam String connId, @RequestParam String path) {
        return sftpService.readText(connId, path);
    }

    @PostMapping("/write")
    public Map<String, Object> writeText(@RequestBody Map<String, Object> body) {
        return sftpService.writeText(str(body.get("connId")), str(body.get("path")), str(body.get("content")),
                !Boolean.FALSE.equals(body.get("backup")));
    }

    @PostMapping("/upload-batch")
    public Map<String, Object> uploadBatch(@RequestParam String connId,
                                           @RequestParam String path,
                                           @RequestParam("files") MultipartFile[] files,
                                           @RequestParam(required = false) String paths) {
        List<String> rel = new ArrayList<>();
        if (paths != null && !paths.isEmpty()) {
            for (String p : paths.split("\\n")) rel.add(p.replace("\\r", "").trim());
        }
        return sftpService.uploadBatch(connId, path, java.util.Arrays.asList(files), rel);
    }

    @GetMapping("/archive")
    public ResponseEntity<byte[]> archive(@RequestParam String connId, @RequestParam String path) {
        byte[] data = sftpService.downloadArchive(connId, path);
        String filename = sftpService.archiveName(path);
        String encoded = URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .body(data);
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static Map<String, Object> ok() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }
}
