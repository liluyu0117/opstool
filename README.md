# OpsTool · 开发运维工作台

OpsTool 是一个**本地运行**的开发 / 运维一体化桌面工作台（Windows / macOS 安装包）。前端 Vue 3 + Vite，后端 Spring Boot 3（内嵌 Tomcat，仅监听 `127.0.0.1`），桌面壳 Electron（内置 jlink 精简 JRE，**不依赖本机 Java**）。

所有数据保存在应用安装目录下的 `data/` 中，不写用户目录；支持自动备份、坚果云 WebDAV 云同步、深浅色主题、自动更新。

![首页 · 我的连接](docs/screenshots/home.png)

---

## 功能特色

### 🗄 开发 · 数据库工作台

- **MySQL（Navicat 风格）**
  - 对象树（库 / 表 / 视图 / 存储过程等懒加载），多连接页签同时打开、各自保留状态
  - 表数据网格：多行多选、行 / 单元格右键菜单、单元格编辑器、行内新增 / 保存 / 撤销、无主键表编辑、整列与区域选择 + `Ctrl+C/Ctrl+V` TSV 粘贴、统一修改；日期 / 日期时间 / 时间字段编辑时自动弹出日期时间选择器（仍保留输入框可直接键入任意值），支持今天 / 现在 / 清除与时分秒选择
  - 库表树：搜索表 / 视图 / 库名并回车直达、最近打开的表、库表展开状态记忆；查询页签支持拖动排序、双击重命名、`Ctrl+T` / `Ctrl+W`、重启恢复；查询历史支持搜索；数据网格支持撤销/重做（`Ctrl+Z` / `Ctrl+Y`）、`enum/set` 可选项选择、新增行日期时间与枚举选择器
  - 设计表：字段 / 索引 / 外键 / 检查 / 触发器 / 选项 / 注释 / SQL 预览
  - 查询：SQL 语法高亮与自动补全、多语句脚本（`SET @var = ...; SELECT ...`）在同一会话连续执行、解释选中 SQL（`EXPLAIN FORMAT=JSON` 树形可视化 / 普通 EXPLAIN 表格）、结果多页签
  - 查询结果导出：CSV / Excel(.xlsx) / JSON / SQL INSERT / TSV；查询脚本可保存到 SQL 库
  - 库右键「转储 SQL 文件」（仅结构 / 结构和数据）、筛选 & 排序条、表头注释提示、友好的中文错误提示
- **Redis（仿 RDM / Tiny RDM）**
  - 左侧 Key 树（按 `:` 前缀折叠、类型徽标、模式搜索、加载更多 / 加载全部、可拖拽调宽）、底部数据库切换
  - `详情 / 键详情 / 命令行` 页签；String / Hash / List / Set / ZSet / Stream / JSON 七种类型查看与编辑、新建 Key、重命名、TTL 实时倒计时、删除
  - 深色终端风格命令行：支持引号参数、↑/↓ 历史、Tab 命令补全、集群 MOVED/ASK 重定向
  - 诊断面板：大 Key 扫描（MEMORY USAGE Top N）、慢查询（SLOWLOG）、集群节点（CLUSTER NODES / INFO）、批量删除
  - 支持 Redis Cluster（逗号分隔多个节点地址）
- **SQL 库**
  - 全局复用的 SQL 脚本库（上线前执行 / 取数 / 数据修复 / 运维 / 自定义分类），不绑定连接与库
  - 内联连接 + 数据库选择、`{{变量}}` 占位符、风险 SQL 确认、版本历史、执行记录、在查询中打开
- **SQL 审计**
  - 记录所有已执行 SQL（查询、SQL 库、表数据增删改、DDL、脚本、表设计器）
  - 可折叠侧边栏、来源 / 状态筛选、搜索、详情在右侧主面板展示
  - 导出 CSV / JSON、敏感字段脱敏开关

| 开发 · SQL 库 | 开发 · SQL 审计 |
| --- | --- |
| ![SQL 库](docs/screenshots/dev-sql.png) | ![SQL 审计](docs/screenshots/dev-audit.png) |

### 🧪 测试 · 抓包调试 / API 请求 / 接口测试

- **抓包调试**：内置 HTTP/HTTPS MITM 代理（默认 `0.0.0.0:9000`），本地根证书管理、一键信任（Windows）、手机 CA 下载（`http://<IP>:<端口>/__opstool/ca.cer`）与 iOS / Android 安装指引；请求列表按协议 / 类型 / 状态码 / 域名 / 方法筛选与搜索，详情查看请求响应头与 Body、响应内容搜索高亮、复制 cURL、重放到 API 请求、导出 HAR
- **API 请求**（Postman 风格）：Params / Headers / Body（none / JSON / form-urlencoded / form-data 文件上传 / raw）/ Auth（Bearer / Basic / API Key）；多标签请求页签、Cookie 自动管理、多环境变量（dev / test / prod）、响应 JSON 树形 / 原始文本、下载响应、搜索高亮、请求历史筛选与重放
- **接口导入导出**：支持 Postman Collection v2.1、OpenAPI 3.0 / Swagger 2.0（JSON / YAML）、YApi、HAR、Insomnia、OpsTool 备份、cURL、Postman 环境变量；导入预览与冲突策略（跳过 / 覆盖 / 另存副本）；目录 / 接口级导入导出
- **接口测试（MVP）**：用例集、断言（状态码 / JSONPath / 响应包含 / 响应时间 / 响应头）、变量提取、`{{var}}` 串联、批量运行、环境选择

| 抓包调试 | API 请求 | 接口测试 |
| --- | --- | --- |
| ![抓包调试](docs/screenshots/test-capture.png) | ![API 请求](docs/screenshots/test-api.png) | ![接口测试](docs/screenshots/test-runner.png) |

### 📅 日历待办与版本记录

- **日历待办**：月 / 周 / 日视图、迷你月历、上一页 / 下一页 / 今天、分类（工作 / 运维 / 个人 / 学习）与快速筛选、搜索；当天待办面板（进度条、快捷添加、编辑弹窗）；有版本发布的日期显示版本标记并跳转
- **工作内容记录**：按日期记录今天做了什么，支持关联到具体版本需求（也可不关联）、填写工时（小时）与完成进度（%）、工作内容说明；右侧当天面板可在「待办 / 工作记录」间切换并汇总当日工时与条数，月 / 周 / 日视图均展示工作记录标记，支持新增、编辑、删除与快速记录，数据随 `plan.json` 一起自动备份与云同步
- **日历右键快捷菜单**：在月视图日期格、周视图日期列、日视图、迷你月历或右侧当天面板上右键，可快速新建待办 / 记录工作内容 / 以当天为发布日新建版本、查看当天、完成当日全部待办、清空当日待办、复制日期
- **版本与需求（合并页）**
  - 版本：版本号、发布日期、状态（计划中 / 开发中 / 待发布 / 已上线）、负责人、版本说明
  - 需求：一个版本挂多个需求，支持**看板（拖拽改状态）/ 列表**切换、按状态分四列、负责人与优先级、需求池（未关联版本）可在编辑时移动到指定版本
  - 上线注意事项：**Vditor 即时渲染（Typora 风格）**，标题 / 列表 / 任务清单 / 表格 / 代码块 / 引用边写边渲染，提供标准模板一键插入

| 日历待办 | 版本与需求 |
| --- | --- |
| ![日历待办](docs/screenshots/calendar.png) | ![版本与需求](docs/screenshots/versions.png) |

### 🧰 工具箱与云笔记

- **云笔记**：Markdown / 空白文档 / 协同表格；目录树、置顶、搜索、拖拽分栏；Markdown 使用 **Vditor 即时渲染（Typora 风格）** 实时编辑；离线资源打包（`/vditor`）
- **工具箱**（5 大分类，全部可用；侧边栏支持搜索工具、收藏、最近使用，当前工具重启后恢复）
  - 开发：JSON 解析（树形折叠）、Git 备忘录、正则备忘录、正则测试、URL 计时、文件信息、端口查杀、Chmod、Cron、Diff、WebSocket / SSE
  - 转换器：时间戳、Base64、URL 编解码、进制转换、JSON ↔ YAML、命名风格
  - 加密：Hash、AES、JWT、随机密码、RSA
  - Web：HTTP 状态码、URL 解析、UA 解析、MIME、Cookie
  - 日常办公：字数统计、待办、番茄钟、计算器

| 云笔记（Vditor 实时渲染） | 工具箱 · JSON 解析 |
| --- | --- |
| ![云笔记](docs/screenshots/tools-notes.png) | ![JSON 解析](docs/screenshots/tools-json.png) |

### ⚙️ 设置、数据与安全

- **设置页**：通用（界面主题浅色 / 深色 / 跟随系统、API 默认超时 / 重定向 / SSL / 代理、数据目录与日志、快捷键说明）、安全与凭据、共享与同步、关于（版本、Java、系统、启动时间、软件更新、数据备份）
- **统一下拉框与表单控件**：全局所有原生 `<select>` / 日期 / 时间选择均已替换为自绘下拉选择（DropSelect）：支持搜索过滤、分组（optgroup）、键盘上下键 / Enter / Esc、自动上下翻转定位、深色主题与长文本省略；表格设计、连接表单、工具栏选择器、日历版本状态 / 需求关联 / 时间选择和用例集建议均使用同一套交互与视觉
- **主题**：顶栏右上角可快速切换主题并记住选择；深色主题覆盖主要页面
- **全局快捷操作**：`Ctrl+K` 全局命令面板（搜索并直达页面 / 连接 / 云笔记 / SQL 库 / API 接口 / 日历版本需求 / 工具 / 快捷操作，支持最近使用）；`Alt+1..7` 切换顶部页面，`Ctrl+1/2/3` 切换开发页连接/SQL库/审计，`/` 聚焦当前列表搜索，`?` 快捷键帮助，`Alt+T` 切换主题；启动自动恢复上次页面、开发会话、日历视图筛选、MySQL 页签、API 草稿、Redis 状态等
- **运维 / Redis / 日历**：服务器列表支持搜索；Docker 容器支持查看最近日志；Redis 持久化命令行历史、当前 db 与选中的 key，慢日志直达诊断；日历支持 `N` 新建待办、`W` 记录工作、`V` 新建版本、`T` 回到今天
- **数据存储**：安装目录 `data/`（连接、SQL 库、云笔记、日历待办 / 版本 / 工作记录、抓包证书、日志等）；首次运行自动迁移旧 `~/.opstool` 并清理
- **重装/升级数据保护**：Windows 安装包与卸载程序会把整个 `data/` 目录（含 SQL 审计、接口请求/历史/测试、连接分组、抓包证书、备份、密钥、同步配置等全部文件）完整备份到 `%LOCALAPPDATA%\OpsToolDataPreserve`，覆盖安装、卸载后重装或更换安装目录时会自动恢复到新的安装目录，确认成功后清理临时暂存；应用启动时也会检查暂存目录作为兜底恢复
- **安全**：连接密码与云同步应用密码使用 AES-GCM 加密存储（`secret.key` 独立存放）；后端仅监听 `127.0.0.1`；导出默认不含密码
- **自动备份**：每日首次启动自动备份到 `data/backups/auto-日期`（保留最近 7 份），设置页可随时「立即备份」
- **云盘同步（坚果云 WebDAV）**：云笔记 / SQL 库 / 连接信息 / 日历待办 / 版本记录 / 工作记录一键同步、合并恢复（恢复前自动备份，支持差异预览）；支持**自动同步**：本地修改约 8 秒后自动上传，启动及定时周期自动对比云端，云端有新改动时先按合并规则合并再上传（自动合并前备份，保留最近 7 份），设置页可开关自动同步并选择同步间隔（1 / 5 / 15 / 30 / 60 分钟）并查看自动同步状态
- **自动更新**：基于 electron-updater 从 GitHub Releases 检查 / 下载 / 安装更新

![设置](docs/screenshots/settings.png)

---

## 技术栈与目录结构

| 层 | 技术 |
| --- | --- |
| 前端 | Vue 3（`<script setup>`）+ Vite + CodeMirror + xterm.js + Vditor |
| 后端 | Spring Boot 3.3 + Java 17 + MySQL JDBC + Jedis + JSch + BouncyCastle |
| 桌面壳 | Electron 45 + electron-builder（NSIS / DMG）+ 内置 jlink 精简 JRE |
| 测试 / CI | Vitest 单测 + GitHub Actions（PR 单测；`v*` tag 三平台打包发布） |

```
backend/     Spring Boot 后端（REST API + 静态资源服务，默认 18080，仅监听 127.0.0.1）
frontend/    Vue 3 + Vite 前端（构建产物输出到 backend/src/main/resources/static）
desktop/     Electron 桌面壳（main.js 启动内置 JRE 的 jar 并打开应用窗口，preload.js 暴露桌面能力）
docs/        README 截图等文档资源
prototype/   早期交互原型（静态 HTML）
.github/workflows/release.yml  发布流水线
```

---

## 下载安装

前往 [GitHub Releases](https://github.com/liluyu0117/opstool/releases) 下载最新安装包：

| 平台 | 文件 |
| --- | --- |
| Windows x64 | `OpsTool-Setup-<version>-win-x64.exe`（NSIS 安装包） |
| macOS Intel | `OpsTool-<version>-mac-x64.dmg` |
| macOS Apple Silicon | `OpsTool-<version>-mac-arm64.dmg` |

> 当前版本未做代码签名，首次运行提示属正常现象，处理方式见下方「未签名安装说明」。

---

## 云盘同步（坚果云 WebDAV）使用说明

1. 坚果云网页端 → 账户信息 → 安全选项 → 第三方应用管理 → 添加应用，获得**应用密码**（不是登录密码）。
2. OpsTool 打开「设置 → 共享与同步 → 云盘同步（坚果云 WebDAV）」：WebDAV 地址保持 `https://dav.jianguoyun.com/dav/`，填写坚果云登录邮箱与应用密码，远程目录默认 `OpsTool`。
3. 点击「测试连接」验证；点击「同步到云盘」上传备份；点击「预览差异」查看云端与本地条目对比；点击「从云盘恢复（合并）」下载并按合并规则恢复。

合并规则：云盘记录较新则更新本地、本地较新保留本地、云盘独有新增、本地独有保留不删除、时间相同但内容不同时保留本地并列出冲突；恢复前自动备份到数据目录下的 `backups/`。跨设备恢复连接时密码会用备份携带的密钥解密后再以本机密钥重新加密。

---

## 本地开发

环境要求：JDK 17、Maven 3.6+、Node.js 20+。

```bash
# 1. 构建前端（输出到 backend/src/main/resources/static；prebuild 会自动复制 Vditor 离线资源）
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
npm run dist:win    # Windows：生成 NSIS 安装包 release/OpsTool-Setup-<version>-win-x64.exe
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
git tag v0.4.0
git push origin v0.4.0
```

发布完成后可在仓库 Releases 页面下载对应安装包：<https://github.com/liluyu0117/opstool/releases>。

> 提示：GitHub 托管的 macOS Runner 偶发排队超时（`The job was not acquired by Runner of type hosted`），在 Actions 运行记录里点击 “Re-run failed jobs” 重试即可。

流水线步骤：前端 `npm ci && npm run build` → 后端 `mvn package` → 将 jar 与 `jlink` 生成当前平台精简 JRE 放入 `desktop/build-resources` → `electron-builder` 生成安装包 → 上传到 GitHub Release。也支持在 Actions 页面手动 `workflow_dispatch` 触发（不上传 Release，产物在运行记录的 Artifacts 中）；PR 与 `master` 推送会运行前端单测。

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
npm test        # vitest：接口导入导出格式转换等单测
```

## 贡献与反馈

- 欢迎提交 Issue / PR：<https://github.com/liluyu0117/opstool/issues>
- 提交代码前请先运行 `cd frontend && npm test` 与 `npm run build` 确认通过。

## 开源协议

本项目采用 **MIT License** 开源，详见 [LICENSE](LICENSE)。

选择 MIT 的原因：协议简洁宽松，允许个人与企业自由使用、修改、分发甚至商用，仅需保留版权声明；同时不提供任何担保、不承担使用风险，适合 OpsTool 这类本地开发运维工具。如果你的使用场景更看重**专利授权条款**或需要更正式的企业合规文本，也可以改为 Apache License 2.0（届时替换 `LICENSE` 文件并更新本节说明即可）。
