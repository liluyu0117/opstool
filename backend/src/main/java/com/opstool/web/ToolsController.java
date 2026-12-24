package com.opstool.web;

import com.opstool.service.ToolsService;
import com.opstool.util.ApiException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/tools")
public class ToolsController {

    private final ToolsService toolsService;

    public ToolsController(ToolsService toolsService) {
        this.toolsService = toolsService;
    }

    @PostMapping("/url-timing")
    public Map<String, Object> urlTiming(@RequestBody Map<String, Object> body) {
        Object url = body.get("url");
        return toolsService.urlTiming(url == null ? "" : String.valueOf(url).trim());
    }

    @GetMapping("/ports")
    public List<Map<String, Object>> ports(@RequestParam int port) {
        return toolsService.portLookup(port);
    }

    @PostMapping("/ports/kill")
    public Map<String, Object> kill(@RequestBody Map<String, Object> body) {
        Object pid = body.get("pid");
        if (pid == null) {
            throw new ApiException("缺少 PID");
        }
        try {
            return toolsService.killPid(Integer.parseInt(String.valueOf(pid).trim()));
        } catch (NumberFormatException e) {
            throw new ApiException("PID 不合法");
        }
    }
}
