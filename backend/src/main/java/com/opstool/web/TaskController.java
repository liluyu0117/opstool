package com.opstool.web;

import com.opstool.service.ScheduledTaskService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/tasks")
public class TaskController {

    private final ScheduledTaskService tasks;

    public TaskController(ScheduledTaskService tasks) {
        this.tasks = tasks;
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        return tasks.list();
    }

    @PostMapping
    public Map<String, Object> save(@RequestBody Map<String, Object> body) {
        return tasks.save(body);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        tasks.delete(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    @PostMapping("/{id}/run")
    public Map<String, Object> run(@PathVariable String id) {
        return tasks.runTask(id);
    }
}
