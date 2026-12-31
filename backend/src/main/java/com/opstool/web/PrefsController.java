package com.opstool.web;

import com.opstool.store.PrefsStore;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/prefs")
public class PrefsController {

    private final PrefsStore store;

    public PrefsController(PrefsStore store) {
        this.store = store;
    }

    @GetMapping
    public Map<String, Object> get() {
        return store.get();
    }

    @PutMapping
    public Map<String, Object> save(@RequestBody Map<String, Object> body) {
        return store.save(body);
    }
}
