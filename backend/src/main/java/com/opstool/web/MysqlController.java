package com.opstool.web;

import com.opstool.service.MysqlService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/mysql")
public class MysqlController {

    private final MysqlService mysqlService;

    public MysqlController(MysqlService mysqlService) {
        this.mysqlService = mysqlService;
    }

    @GetMapping("/databases")
    public List<Map<String, Object>> databases(@RequestParam String connId) {
        return mysqlService.listDatabases(connId);
    }

    @GetMapping("/tables")
    public List<Map<String, Object>> tables(@RequestParam String connId,
                                            @RequestParam String database) {
        return mysqlService.listTables(connId, database);
    }

    @GetMapping("/columns")
    public Map<String, Object> columns(@RequestParam String connId, @RequestParam String database) {
        return mysqlService.columnsMap(connId, database);
    }

    @GetMapping("/objects")
    public Map<String, Object> objects(@RequestParam String connId, @RequestParam String database) {
        return mysqlService.objects(connId, database);
    }

    @GetMapping("/object-counts")
    public Map<String, Object> objectCounts(@RequestParam String connId, @RequestParam String database) {
        return mysqlService.objectCounts(connId, database);
    }

    @GetMapping("/table-meta")
    public Map<String, Object> tableMeta(@RequestParam String connId,
                                         @RequestParam String database,
                                         @RequestParam String table) {
        return mysqlService.tableMeta(connId, database, table);
    }

    @GetMapping("/table-data")
    public Map<String, Object> tableData(@RequestParam String connId,
                                         @RequestParam String database,
                                         @RequestParam String table,
                                         @RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "100") int size,
                                         @RequestParam(required = false) String orderBy,
                                         @RequestParam(required = false) String orderDir,
                                         @RequestParam(required = false) String filter,
                                         @RequestParam(required = false) String filters,
                                         @RequestParam(required = false) String sorts) {
        return mysqlService.tableData(connId, database, table, page, size, orderBy, orderDir, filter, filters, sorts);
    }

    @GetMapping("/table-count")
    public Map<String, Object> tableCount(@RequestParam String connId,
                                          @RequestParam String database,
                                          @RequestParam String table,
                                          @RequestParam(required = false) String filter,
                                          @RequestParam(required = false) String filters) {
        return mysqlService.tableCount(connId, database, table, filter, filters);
    }

    @GetMapping("/column-values")
    public Map<String, Object> columnValues(@RequestParam String connId,
                                            @RequestParam String database,
                                            @RequestParam String table,
                                            @RequestParam String column,
                                            @RequestParam(defaultValue = "200") int limit) {
        return mysqlService.columnValues(connId, database, table, column, limit);
    }

    @PostMapping("/row/insert")
    public Map<String, Object> insertRow(@RequestBody Map<String, Object> body) {
        return mysqlService.insertRow(String.valueOf(body.get("connId")), body);
    }

    @PostMapping("/row/update")
    public Map<String, Object> updateRow(@RequestBody Map<String, Object> body) {
        return mysqlService.updateRow(String.valueOf(body.get("connId")), body);
    }

    @PostMapping("/row/delete")
    public Map<String, Object> deleteRow(@RequestBody Map<String, Object> body) {
        return mysqlService.deleteRow(String.valueOf(body.get("connId")), body);
    }

    @PostMapping("/ddl")
    public Map<String, Object> ddl(@RequestBody Map<String, Object> body) {
        return mysqlService.executeDdl(String.valueOf(body.get("connId")), body.get("database") == null ? "" : String.valueOf(body.get("database")), String.valueOf(body.get("sql")));
    }

    @PostMapping("/create-table")
    public Map<String, Object> createTable(@RequestBody Map<String, Object> body) {
        return mysqlService.createTable(String.valueOf(body.get("connId")), body);
    }

    @PostMapping("/alter-table")
    public Map<String, Object> alterTable(@RequestBody Map<String, Object> body) {
        return mysqlService.alterTable(String.valueOf(body.get("connId")), body);
    }

    @GetMapping("/table-design")
    public Map<String, Object> tableDesign(@RequestParam String connId,
                                           @RequestParam String database,
                                           @RequestParam String table) {
        return mysqlService.tableDesign(connId, database, table);
    }

    @PostMapping("/design-preview")
    public Map<String, Object> designPreview(@RequestBody Map<String, Object> body) {
        return mysqlService.designPreview(String.valueOf(body.get("connId")), body);
    }

    @PostMapping("/design-apply")
    public Map<String, Object> designApply(@RequestBody Map<String, Object> body) {
        return mysqlService.designApply(String.valueOf(body.get("connId")), body);
    }

    @GetMapping("/charsets")
    public Map<String, Object> charsets(@RequestParam String connId) {
        return mysqlService.charsets(connId);
    }

    @PostMapping("/create-database")
    public Map<String, Object> createDatabase(@RequestBody Map<String, Object> body) {
        return mysqlService.createDatabase(String.valueOf(body.get("connId")), body);
    }

    @PostMapping("/rename-table")
    public Map<String, Object> renameTable(@RequestBody Map<String, Object> body) {
        return mysqlService.renameTable(String.valueOf(body.get("connId")), body);
    }

    @PostMapping("/truncate-table")
    public Map<String, Object> truncateTable(@RequestBody Map<String, Object> body) {
        return mysqlService.truncateTable(String.valueOf(body.get("connId")), body);
    }

    @PostMapping("/empty-table")
    public Map<String, Object> emptyTable(@RequestBody Map<String, Object> body) {
        return mysqlService.emptyTable(String.valueOf(body.get("connId")), body);
    }

    @PostMapping("/drop-object")
    public Map<String, Object> dropObject(@RequestBody Map<String, Object> body) {
        return mysqlService.dropObject(String.valueOf(body.get("connId")), body);
    }

    @GetMapping("/dump")
    public Map<String, Object> dump(@RequestParam String connId,
                                    @RequestParam String database,
                                    @RequestParam(required = false) String table,
                                    @RequestParam(required = false, defaultValue = "all") String mode) {
        return mysqlService.dump(connId, database, table, mode);
    }

    @PostMapping("/run-script")
    public Map<String, Object> runScript(@RequestBody Map<String, Object> body) {
        return mysqlService.runScript(String.valueOf(body.get("connId")),
                body.get("database") == null ? "" : String.valueOf(body.get("database")),
                body.get("sql") == null ? "" : String.valueOf(body.get("sql")));
    }

    @PostMapping("/query")
    public Map<String, Object> query(@RequestBody Map<String, String> body) {
        String source = body.get("source");
        if (source == null || source.isBlank()) {
            source = "查询";
        }
        return mysqlService.execute(body.get("connId"), body.get("database"), body.get("sql"), source.trim());
    }

    // ---------- 数据导出 / 导入 / 数据字典 ----------
    @GetMapping("/export-rows")
    public Map<String, Object> exportRows(@RequestParam String connId, @RequestParam String database, @RequestParam String table,
                                          @RequestParam(required = false) String columns,
                                          @RequestParam(required = false) String filter,
                                          @RequestParam(defaultValue = "10000") int limit) {
        return mysqlService.exportRows(connId, database, table, columns, filter, limit);
    }

    @PostMapping("/import-rows")
    public Map<String, Object> importRows(@RequestBody Map<String, Object> body) {
        return mysqlService.importRows(String.valueOf(body.get("connId")), body);
    }

    @GetMapping("/data-dictionary")
    public Map<String, Object> dataDictionary(@RequestParam String connId, @RequestParam String database,
                                              @RequestParam(required = false) String table) {
        return mysqlService.dataDictionary(connId, database, table);
    }

    // ---------- 服务器会话 / 状态 ----------
    @GetMapping("/processlist")
    public List<Map<String, Object>> processList(@RequestParam String connId) {
        return mysqlService.processList(connId);
    }

    @GetMapping("/server-info")
    public Map<String, Object> serverInfo(@RequestParam String connId) {
        return mysqlService.serverInfo(connId);
    }

    @PostMapping("/kill")
    public Map<String, Object> kill(@RequestBody Map<String, Object> body) {
        long id;
        try { id = Long.parseLong(String.valueOf(body.get("id")).trim()); } catch (Exception e) { throw new com.opstool.util.ApiException("会话 ID 无效"); }
        return mysqlService.killProcess(String.valueOf(body.get("connId")), id);
    }

    // ---------- 视图 / 存储过程 / 函数 / 触发器 / 事件 ----------
    @GetMapping("/object-list")
    public List<Map<String, Object>> objectList(@RequestParam String connId, @RequestParam String database, @RequestParam String kind) {
        return mysqlService.objectList(connId, database, kind);
    }

    @GetMapping("/object-ddl")
    public Map<String, Object> objectDdl(@RequestParam String connId, @RequestParam String database, @RequestParam String kind, @RequestParam String name) {
        return mysqlService.objectDdl(connId, database, kind, name);
    }

    // ---------- SQL 文件恢复 ----------
    @PostMapping("/restore-sql")
    public Map<String, Object> restoreSql(@RequestBody Map<String, Object> body) {
        boolean stop = Boolean.TRUE.equals(body.get("stopOnError"));
        return mysqlService.restoreScript(String.valueOf(body.get("connId")),
                body.get("database") == null ? "" : String.valueOf(body.get("database")),
                body.get("sql") == null ? "" : String.valueOf(body.get("sql")), stop);
    }

    // ---------- 结构 / 数据对比同步 ----------
    @PostMapping("/schema-compare")
    public Map<String, Object> schemaCompare(@RequestBody Map<String, Object> body) {
        return mysqlService.schemaCompare(str(body.get("sourceConnId")), str(body.get("sourceDatabase")),
                str(body.get("targetConnId")), str(body.get("targetDatabase")));
    }

    @PostMapping("/data-compare")
    public Map<String, Object> dataCompare(@RequestBody Map<String, Object> body) {
        return mysqlService.dataCompare(str(body.get("sourceConnId")), str(body.get("sourceDatabase")), str(body.get("sourceTable")),
                str(body.get("targetConnId")), str(body.get("targetDatabase")), str(body.get("targetTable")));
    }

    @PostMapping("/apply-statements")
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> applyStatements(@RequestBody Map<String, Object> body) {
        java.util.List<String> stmts = new java.util.ArrayList<>();
        if (body.get("statements") instanceof List<?> l) for (Object o : l) if (o != null) stmts.add(String.valueOf(o));
        return mysqlService.applyStatements(str(body.get("connId")), str(body.get("database")), stmts, !Boolean.FALSE.equals(body.get("stopOnError")));
    }

    // ---------- 用户 / 权限 ----------
    @GetMapping("/users")
    public List<Map<String, Object>> users(@RequestParam String connId) {
        return mysqlService.listUsers(connId);
    }

    @PostMapping("/users")
    public Map<String, Object> createUser(@RequestBody Map<String, Object> body) {
        return mysqlService.createUser(str(body.get("connId")), body);
    }

    @PostMapping("/user-privilege")
    public Map<String, Object> userPrivilege(@RequestBody Map<String, Object> body) {
        return mysqlService.userPrivilege(str(body.get("connId")), body);
    }

    // ---------- 数据生成 / ER / 外键参考 ----------
    @PostMapping("/generate-data")
    public Map<String, Object> generateData(@RequestBody Map<String, Object> body) {
        return mysqlService.generateData(str(body.get("connId")), body);
    }

    @GetMapping("/er-diagram")
    public Map<String, Object> erDiagram(@RequestParam String connId, @RequestParam String database) {
        return mysqlService.erDiagram(connId, database);
    }

    @GetMapping("/fk-values")
    public Map<String, Object> fkValues(@RequestParam String connId, @RequestParam String database, @RequestParam String table, @RequestParam String column) {
        return mysqlService.foreignKeyValues(connId, database, table, column);
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

}
