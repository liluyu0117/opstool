# OpsTool · 开发运维工作台

OpsTool 是一个本地运行的开发 / 运维一体化桌面工作台（Windows / macOS 安装包），前端 Vue 3 + Vite，后端 Spring Boot 3（内嵌 Tomcat），桌面壳 Electron（内置 jlink 精简 JRE，不依赖本机 Java）。

## 功能概览

- **数据库工作台（MySQL）**：Navicat 风格对象树、库/表懒加载、表数据网格（多行多选、行/单元格右键、单元格编辑器、行内新增/保存/撤销、无主键表编辑）、Navicat 风格设计表（字段/索引/外键/检查/触发器/选项/注释/SQL 预览）、筛选 & 排序条、SQL 查询（语法高亮/自动补全/右键菜单/多结果页签）、表头注释提示、友好的错误提示与重试。
- **数据库工作台（Redis）**：仿 Tiny RDM / RDM —— 左侧 Key 树（按 `:` 前缀折叠、类型徽标、模式搜索、加载更多/加载全部）、底部数据库切换、右侧 `详情 / 键详情 / 命令行` 页签；String/Hash/List/Set/ZSet/Stream/JSON 查看与编辑、新建 Key、重命名、设置 TTL（实时倒计时）、删除、版本化执行记录；深色终端命令行（支持引号参数、历史、集群 MOVED/ASK 重定向）；支持 Redis Cluster（逗号分隔多节点地址）。
- **SQL 库**：全局复用的 SQL 脚本库（上线前执行 / 取数 SQL / 数据修复 / 运维 / 自定义分类、标签、描述、版本历史、执行记录），脚本不绑定连接与库；编辑区可直接选择连接与数据库后运行，支持 `{{变量}}` 占位符、风险（UPDATE/DELETE 无 WHERE、DROP/TRUNCATE 等）确认、`在查询中打开` 以及从查询页保存到 SQL 库。
- **开发页**：连接列表移至顶部工具栏，支持多连接同时打开各自保留工作台状态。
- **工具箱**：JSON 解析、Git/正则备忘录、正则测试、URL 计时、文件信息、端口查杀、Chmod、Cron、Diff、WebSocket/SSE 演示；云笔记（Markdown/空白文档/协同表格，目录树，可拖拽分栏）。
- **连接管理**：MySQL / Redis / SSH，本地 AES-GCM 加密存储凭据；数据保存在**应用安装目录下的 `data/`**（`connections.json`、`notes.json`、`sql_library.json`、`shares.json`、`sync.json` 等，不再写入 C 盘用户目录的 `~/.opstool`；首次运行会自动把旧的 `~/.opstool` 数据迁移过去并清理旧目录；也可用环境变量 `OPSTOOL_DATA_DIR` 或 JVM 参数 `-Dopstool.data.dir` 覆盖）。
- **云盘同步（坚果云 WebDAV）**：在「设置 → 共享与同步」配置坚果云账号与应用密码，可将 **云笔记 / SQL 库 / 连接信息** 一键同步到云盘（远程目录默认 `OpsTool`，包含 `notes.json`、`sql_library.json`、`connections.json`、`manifest.json`）；支持从云盘**合并恢复**（云盘较新则更新本地、本地较新保留本地、云盘独有新增、本地独有保留，冲突列出并保留本地；恢复前自动备份到数据目录下的 `backups/restore-<时间>/`）。跨设备恢复连接时密码会用备份携带的密钥解密后再以本机密钥重新加密。

## 目录结构

```
backend/    Spring Boot 3 后端（REST API + 静态资源服务，端口默认 18080，仅监听 127.0.0.1）
frontend/   Vue 3 + Vite 前端（构建产物输出到 backend/src/main/resources/static）
desktop/    Electron 桌面壳（main.js 启动内置 JRE 的 jar，并打开应用窗口）
prototype/  早期交互原型（静态 HTML）
.github/workflows/release.yml  发布流水线
```

## 云盘同步（坚果云 WebDAV）使用说明

1. 坚果云网页端 → 账户信息 → 安全选项 → 第三方应用管理 → 添加应用，获得**应用密码**（不是登录密码）。
2. OpsTool 打开「设置 → 共享与同步 → 云盘同步（坚果云 WebDAV）」：WebDAV 地址保持 `https://dav.jianguoyun.com/dav/`，填写坚果云登录邮箱与应用密码，远程目录默认 `OpsTool`。
3. 点击「测试连接」验证；点击「同步到云盘」上传备份；点击「从云盘恢复（合并）」下载并按上述合并规则恢复。

## 本地开发

环境要求：JDK 17、Maven 3.6+、Node.js 20+。

```bash
# 1. 构建前端（输出到 backend/src/main/resources/static）
cd frontend
npm install
npm run build

# 2. 构建并启动后端
cd ../backend
mvn -DskipTests package
java -jar target/ops-tool.jar
# 访问 http://127.0.0.1:18080

# 前端开发模式（可选，代理到 18080）
cd ../frontend
npm run dev
```

## 本地构建安装包

`desktop/package.json` 使用 electron-builder 打包，桌面壳从 `desktop/build-resources/` 读取 `app.jar` 与对应平台的 `jre`：

```bash
# 准备资源
mkdir -p desktop/build-resources
cp backend/target/ops-tool.jar desktop/build-resources/app.jar
jlink --add-modules java.base,java.compiler,java.datatransfer,java.xml,java.prefs,java.desktop,java.instrument,java.logging,java.management,java.security.sasl,java.naming,java.rmi,java.management.rmi,java.net.http,java.scripting,java.security.jgss,java.transaction.xa,java.sql,java.sql.rowset,java.xml.crypto,java.se,jdk.charsets,jdk.crypto.ec,jdk.crypto.cryptoki,jdk.localedata,jdk.unsupported,jdk.zipfs \
  --strip-debug --no-man-pages --no-header-files --compress=2 --output desktop/build-resources/jre

cd desktop
npm install
npm run dist:win    # Windows：生成 NSIS 安装包 release/OpsTool-Setup-0.2.0-win-x64.exe
npm run dist:mac    # macOS：生成 DMG 安装包（需在 macOS 上执行）
```

## 发布流水线（GitHub Actions）

仓库地址：<https://github.com/liluyu0117/opstool>

推送 `v` 开头的 tag 后，`.github/workflows/release.yml` 会自动在三个 runner 上并行构建并发布到对应的 GitHub Release：

| Runner | 产物 |
| --- | --- |
| windows-latest | `OpsTool-Setup-<version>-win-x64.exe`（NSIS 安装包） |
| macos-15-intel (x64) | `OpsTool-<version>-mac-x64.dmg` |
| macos-15 (arm64) | `OpsTool-<version>-mac-arm64.dmg` |

```bash
git tag v0.2.0
git push origin v0.2.0
```

发布完成后可在仓库 Releases 页面下载对应安装包：<https://github.com/liluyu0117/opstool/releases>。

> 提示：GitHub 托管的 macOS Runner 偶发排队超时（`The job was not acquired by Runner of type hosted`），在 Actions 运行记录里点击 “Re-run failed jobs” 重试即可。

流水线步骤：前端 `npm ci && npm run build` → 后端 `mvn package` → 将 jar 与 `jlink` 生成当前平台精简 JRE 放入 `desktop/build-resources` → `electron-builder` 生成安装包 → 上传到 GitHub Release（可在仓库 Releases 页面下载）。也支持在 Actions 页面手动 `workflow_dispatch` 触发（不上传 Release，产物在运行记录的 Artifacts 中）。

## 未签名安装说明（当前版本）

当前发布包**没有配置代码签名证书**，系统可能给出安全提示，属于正常现象：

- **Windows**：双击 `OpsTool-Setup-<version>-win-x64.exe`，若出现 SmartScreen 蓝色提示，点击「更多信息」→「仍要运行」。
- **macOS**：首次打开若提示「无法验证开发者」，在 Finder 中右键 OpsTool →「打开」，或执行：
  ```bash
  xattr -dr com.apple.quarantine /Applications/OpsTool.app
  ```

### 预留签名配置（拿到证书后直接生效）

电子打包使用 electron-builder，已兼容其标准环境变量，无需改代码：

| 变量 | 用途 |
| --- | --- |
| `CSC_LINK` | 证书文件路径或 base64（Windows `.pfx` / macOS `.p12`） |
| `CSC_KEY_PASSWORD` | 证书密码 |
| `APPLE_ID` + `APPLE_APP_SPECIFIC_PASSWORD` + `APPLE_TEAM_ID` | macOS 公证（notarize） |

将以上变量配置到 GitHub 仓库 Secrets，并在 workflow 中注入即可产出已签名/公证安装包。Windows OV/EV 证书自 2023 年起需要硬件 Token 或云 HSM（如 Azure Trusted Signing、DigiCert KeyLocker、SSL.com eSigner）。

## 测试

```bash
cd frontend
npm test        # vitest：接口导入导出格式转换单测
```

CI（`.github/workflows/release.yml`）会在 PR 与 `master` 推送时运行单测；tag `v*` 推送时执行三平台打包并发布 Release。
