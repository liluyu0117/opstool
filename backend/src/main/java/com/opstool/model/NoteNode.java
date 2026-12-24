package com.opstool.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class NoteNode {
    public String id;
    public String type; // folder | doc | markdown | sheet
    public String name = "无标题";
    public String content = "";
    public boolean pinned;
    public boolean expanded;
    public long updated = System.currentTimeMillis();
    public Map<String, String> cells = new LinkedHashMap<>();
    public List<NoteNode> children = new ArrayList<>();
}
