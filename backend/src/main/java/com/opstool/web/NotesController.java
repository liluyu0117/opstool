package com.opstool.web;

import com.opstool.model.NoteNode;
import com.opstool.store.NotesStore;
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
@RequestMapping("/api/notes")
public class NotesController {

    private final NotesStore store;

    public NotesController(NotesStore store) {
        this.store = store;
    }

    @GetMapping
    public List<NoteNode> tree() {
        return store.tree();
    }

    @PostMapping
    public NoteNode create(@RequestBody Map<String, Object> body) {
        return store.create(body);
    }

    @PutMapping("/{id}")
    public NoteNode update(@PathVariable String id, @RequestBody Map<String, Object> body) {
        return store.update(id, body);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        store.delete(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    @PostMapping("/{id}/duplicate")
    public NoteNode duplicate(@PathVariable String id) {
        return store.duplicate(id);
    }
}
