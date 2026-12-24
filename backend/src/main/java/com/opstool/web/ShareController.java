package com.opstool.web;

import com.opstool.service.ShareService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/shares")
public class ShareController {

    private final ShareService shareService;

    public ShareController(ShareService shareService) {
        this.shareService = shareService;
    }

    @GetMapping
    public Map<String, Object> overview() {
        return shareService.overview();
    }

    @PostMapping
    public Map<String, Object> create(@RequestBody Map<String, Object> body) {
        return shareService.create(body);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> revoke(@PathVariable String id) {
        shareService.revoke(id);
        return Map.of("ok", true);
    }

    @PostMapping("/import")
    public Map<String, Object> importCode(@RequestBody Map<String, Object> body) {
        return shareService.importCode(body);
    }
}
