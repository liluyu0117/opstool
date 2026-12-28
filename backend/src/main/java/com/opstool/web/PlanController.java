package com.opstool.web;

import com.opstool.store.PlanStore;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 日历待办 / 版本记录 / 需求：整份状态读写（前端防抖保存）。
 */
@RestController
@RequestMapping("/api/plan")
public class PlanController {

    private final PlanStore store;

    public PlanController(PlanStore store) {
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
