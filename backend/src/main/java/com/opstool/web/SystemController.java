package com.opstool.web;

import com.opstool.util.AppPaths;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/system")
public class SystemController {

    @GetMapping("/paths")
    public Map<String, Object> paths() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dataDir", AppPaths.dataDir().toString());
        out.put("legacyDir", Paths.get(System.getProperty("user.home"), ".opstool").toAbsolutePath().toString());
        return out;
    }
}
