package com.opstool.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.opstool.model.NoteNode;
import com.opstool.util.ApiException;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Component
public class NotesStore {

    private static final Set<String> TYPES = Set.of("folder", "doc", "markdown", "sheet");

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = Paths.get(System.getProperty("user.home"), ".opstool");
    private final Path file = dir.resolve("notes.json");
    private List<NoteNode> tree = new ArrayList<>();

    @PostConstruct
    public synchronized void load() {
        try {
            if (Files.exists(file)) {
                tree = mapper.readValue(Files.readString(file, StandardCharsets.UTF_8),
                        new TypeReference<List<NoteNode>>() {});
            } else {
                tree = defaultTree();
                persist();
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to read notes: " + e.getMessage(), e);
        }
    }

    private List<NoteNode> defaultTree() {
        List<NoteNode> list = new ArrayList<>();
        NoteNode folder = new NoteNode();
        folder.id = "f-test";
        folder.type = "folder";
        folder.name = "测试";
        folder.expanded = true;

        NoteNode doc = new NoteNode();
        doc.id = "n-doc1";
        doc.type = "doc";
        doc.name = "111123";
        doc.content = "1231111231312";
        folder.children.add(doc);

        NoteNode md = new NoteNode();
        md.id = "n-md1";
        md.type = "markdown";
        md.name = "无标题";
        md.pinned = true;
        md.content = "# 欢迎使用云笔记\n\n支持 **Markdown**，可以写标题、列表、代码，也可以插入图片。\n\n- 左侧编辑，右侧实时预览\n- 支持标题、加粗、行内代码、代码块\n- 内容自动保存在本机\n\n```sql\nSELECT * FROM orders LIMIT 10;\n```";
        folder.children.add(md);

        NoteNode sheet = new NoteNode();
        sheet.id = "n-sheet1";
        sheet.type = "sheet";
        sheet.name = "无标题";
        folder.children.add(sheet);
        list.add(folder);

        NoteNode work = new NoteNode();
        work.id = "f-work";
        work.type = "folder";
        work.name = "工作记录";
        NoteNode deploy = new NoteNode();
        deploy.id = "n-md2";
        deploy.type = "markdown";
        deploy.name = "部署清单";
        deploy.content = "## 上线检查\n\n- 备份数据库\n- 发布新版本\n- 检查健康接口 `/actuator/health`\n- 通知相关同学";
        work.children.add(deploy);
        list.add(work);

        NoteNode rootMd = new NoteNode();
        rootMd.id = "n-md3";
        rootMd.type = "markdown";
        rootMd.name = "无标题";
        rootMd.content = "支持 Markdown，可以写标题、列表、代码，也可以插入图片。";
        list.add(rootMd);
        return list;
    }

    public synchronized List<NoteNode> tree() {
        return tree;
    }

    public synchronized NoteNode get(String id) {
        return find(tree, id);
    }

    private NoteNode find(List<NoteNode> nodes, String id) {
        if (nodes == null) {
            return null;
        }
        for (NoteNode n : nodes) {
            if (n.id.equals(id)) {
                return n;
            }
            if ("folder".equals(n.type)) {
                NoteNode r = find(n.children, id);
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    private List<NoteNode> findParentList(List<NoteNode> nodes, String id) {
        if (nodes == null) {
            return null;
        }
        for (NoteNode n : nodes) {
            if (n.id.equals(id)) {
                return nodes;
            }
            if ("folder".equals(n.type)) {
                List<NoteNode> r = findParentList(n.children, id);
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    public synchronized NoteNode create(Map<String, Object> body) {
        String type = str(body.get("type"), "markdown");
        if (!TYPES.contains(type)) {
            throw new ApiException("不支持的笔记类型: " + type);
        }
        String name = str(body.get("name"), "").trim();
        if (name.isEmpty()) {
            name = "folder".equals(type) ? "新建文件夹" : "无标题";
        }
        String parentId = str(body.get("parentId"), "").trim();
        NoteNode node = new NoteNode();
        node.id = ("folder".equals(type) ? "f-" : "n-") + UUID.randomUUID().toString().substring(0, 8);
        node.type = type;
        node.name = name;
        if ("folder".equals(type)) {
            node.expanded = true;
        }
        List<NoteNode> target = tree;
        if (!parentId.isEmpty()) {
            NoteNode parent = find(tree, parentId);
            if (parent == null || !"folder".equals(parent.type)) {
                throw new ApiException("目标文件夹不存在");
            }
            parent.expanded = true;
            target = parent.children;
        }
        target.add(node);
        persist();
        return node;
    }

    public synchronized NoteNode update(String id, Map<String, Object> body) {
        NoteNode n = get(id);
        if (n == null) {
            throw new ApiException("笔记不存在");
        }
        if (body.containsKey("name")) {
            String name = str(body.get("name"), "").trim();
            n.name = name.isEmpty() ? "无标题" : name;
        }
        if (body.containsKey("content")) {
            n.content = str(body.get("content"), "");
        }
        if (body.containsKey("pinned")) {
            Object p = body.get("pinned");
            n.pinned = p instanceof Boolean ? (Boolean) p : Boolean.parseBoolean(String.valueOf(p));
        }
        if (body.containsKey("expanded")) {
            Object p = body.get("expanded");
            n.expanded = p instanceof Boolean ? (Boolean) p : Boolean.parseBoolean(String.valueOf(p));
        }
        if (body.containsKey("cells") && body.get("cells") instanceof Map) {
            Map<String, String> cells = new java.util.LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) body.get("cells")).entrySet()) {
                cells.put(String.valueOf(e.getKey()), e.getValue() == null ? "" : String.valueOf(e.getValue()));
            }
            n.cells = cells;
        }
        n.updated = System.currentTimeMillis();
        persist();
        return n;
    }

    public synchronized void delete(String id) {
        List<NoteNode> list = findParentList(tree, id);
        if (list == null) {
            throw new ApiException("笔记不存在");
        }
        list.removeIf(n -> n.id.equals(id));
        persist();
    }

    public synchronized NoteNode duplicate(String id) {
        List<NoteNode> list = findParentList(tree, id);
        if (list == null) {
            throw new ApiException("笔记不存在");
        }
        int idx = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(id)) {
                idx = i;
                break;
            }
        }
        NoteNode src = list.get(idx);
        NoteNode copy;
        try {
            copy = mapper.readValue(mapper.writeValueAsString(src), NoteNode.class);
        } catch (Exception e) {
            throw new ApiException("复制失败: " + e.getMessage());
        }
        copy.id = ("folder".equals(copy.type) ? "f-" : "n-") + UUID.randomUUID().toString().substring(0, 8);
        copy.name = copy.name + " 副本";
        copy.pinned = false;
        copy.updated = System.currentTimeMillis();
        reassignIds(copy.children);
        list.add(idx + 1, copy);
        persist();
        return copy;
    }

    private void reassignIds(List<NoteNode> nodes) {
        if (nodes == null) {
            return;
        }
        for (NoteNode n : nodes) {
            n.id = ("folder".equals(n.type) ? "f-" : "n-") + UUID.randomUUID().toString().substring(0, 8);
            n.updated = System.currentTimeMillis();
            reassignIds(n.children);
        }
    }

    private static String str(Object o, String def) {
        return o == null ? def : String.valueOf(o);
    }

    /**
     * Merge a remote notes tree into the local one.
     * - remote-only nodes are added into the matching folder / root (never deletes local-only notes)
     * - same id: newer {@code updated} wins; if local is newer (or timestamps tie with different content) local is kept and reported as a conflict
     * - folders are merged recursively by children id
     */
    public synchronized Map<String, Object> mergeFromRemote(List<NoteNode> remote) {
        int[] c = new int[4]; // added, updated, keptLocal, unchanged
        List<String> conflicts = new ArrayList<>();
        mergeList(tree, remote == null ? new ArrayList<>() : remote, c, conflicts);
        if (c[0] + c[1] > 0) {
            persist();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("added", c[0]);
        out.put("updated", c[1]);
        out.put("keptLocal", c[2]);
        out.put("unchanged", c[3]);
        out.put("conflicts", conflicts);
        return out;
    }

    private List<NoteNode> mergeList(List<NoteNode> local, List<NoteNode> remote, int[] c, List<String> conflicts) {
        Map<String, NoteNode> localById = new HashMap<>();
        for (NoteNode n : local) {
            if (n != null && n.id != null) {
                localById.put(n.id, n);
            }
        }
        for (NoteNode rn : remote) {
            if (rn == null || rn.id == null || rn.id.isEmpty()) {
                continue;
            }
            if (rn.type == null || !TYPES.contains(rn.type)) {
                continue;
            }
            if (rn.children == null) {
                rn.children = new ArrayList<>();
            }
            NoteNode ln = localById.get(rn.id);
            if (ln == null) {
                local.add(copyNote(rn));
                c[0] += countNotes(rn);
                continue;
            }
            boolean bothFolders = "folder".equals(ln.type) && "folder".equals(rn.type);
            if (bothFolders) {
                if (ln.children == null) {
                    ln.children = new ArrayList<>();
                }
                int beforeAdded = c[0];
                int beforeUpdated = c[1];
                mergeList(ln.children, rn.children, c, conflicts);
                boolean childChanged = c[0] > beforeAdded || c[1] > beforeUpdated;
                boolean metaDiff = !Objects.equals(ln.name, rn.name) || ln.pinned != rn.pinned;
                if (rn.updated > ln.updated) {
                    ln.name = rn.name;
                    ln.pinned = rn.pinned;
                    ln.updated = rn.updated;
                    if (metaDiff) {
                        c[1]++;
                    } else if (!childChanged) {
                        c[3]++;
                    }
                } else if (metaDiff) {
                    c[2]++;
                    conflicts.add(ln.name == null ? "未命名文件夹" : ln.name);
                } else if (!childChanged) {
                    c[3]++;
                }
            } else {
                boolean diff = !Objects.equals(ln.type, rn.type) || !Objects.equals(ln.name, rn.name)
                        || !Objects.equals(ln.content, rn.content) || ln.pinned != rn.pinned
                        || !sameCells(ln.cells, rn.cells);
                if (rn.updated > ln.updated) {
                    ln.type = rn.type;
                    ln.name = rn.name;
                    ln.content = rn.content == null ? "" : rn.content;
                    ln.pinned = rn.pinned;
                    ln.cells = rn.cells == null ? new LinkedHashMap<>() : new LinkedHashMap<>(rn.cells);
                    ln.updated = rn.updated;
                    ln.children = new ArrayList<>();
                    if (diff) {
                        c[1]++;
                    } else {
                        c[3]++;
                    }
                } else if (diff) {
                    c[2]++;
                    conflicts.add(ln.name == null ? "未命名" : ln.name);
                } else {
                    c[3]++;
                }
            }
        }
        return local;
    }

    private static boolean sameCells(Map<String, String> a, Map<String, String> b) {
        Map<String, String> ma = a == null ? new LinkedHashMap<>() : a;
        Map<String, String> mb = b == null ? new LinkedHashMap<>() : b;
        if (ma.size() != mb.size()) {
            return false;
        }
        for (Map.Entry<String, String> e : ma.entrySet()) {
            if (!Objects.equals(e.getValue(), mb.get(e.getKey()))) {
                return false;
            }
        }
        return true;
    }

    private static int countNotes(NoteNode n) {
        int n1 = 1;
        if (n.children != null) {
            for (NoteNode ch : n.children) {
                n1 += countNotes(ch);
            }
        }
        return n1;
    }

    private static NoteNode copyNote(NoteNode n) {
        NoteNode c = new NoteNode();
        c.id = n.id;
        c.type = n.type;
        c.name = n.name;
        c.content = n.content == null ? "" : n.content;
        c.pinned = n.pinned;
        c.expanded = n.expanded;
        c.updated = n.updated;
        c.cells = n.cells == null ? new LinkedHashMap<>() : new LinkedHashMap<>(n.cells);
        c.children = new ArrayList<>();
        if (n.children != null) {
            for (NoteNode ch : n.children) {
                c.children.add(copyNote(ch));
            }
        }
        return c;
    }

    private void persist() {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("notes.json.tmp");
            Files.writeString(tmp, mapper.writeValueAsString(tree), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to save notes: " + e.getMessage(), e);
        }
    }
}
