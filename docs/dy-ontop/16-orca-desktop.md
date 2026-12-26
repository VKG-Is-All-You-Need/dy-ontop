# Dynamic Ontop Studio 桌面版

Dynamic Ontop Studio 是基于 Orca v1.4.316 二次开发的 Electron 桌面软件。菜单、项目、标签页、拆分窗格、右键操作、Bot、Chat、模型选择器和会话记录沿用 Orca。Studio 提供自己的名称、图标和动态本体工作台。主进程、预加载和渲染器从固定源码提交构建，上游 MIT 许可随软件安装。 [Orca v1.4.316](https://github.com/stablyai/orca/tree/2c4d6387ff75d332e5c5189f6b1e575cd877dfef)

```mermaid
flowchart LR
    Workbench["动态本体工作台"] --> Workspace
    Desktop["Dynamic Ontop Studio 桌面与 Bot"] --> Provider["原生提供者与官方 CLI"]
    Provider --> Tool["Studio 本机 MCP"]
    Tool --> Workspace["Dynamic Ontop Java 工作区工具"]
    Workspace --> Ontop["Ontop 本体与查询"]
    Workspace --> Actions["已发布的 Action 预检"]
    Operator["操作者明确确认"] --> Service["Action 服务、PostgreSQL 事务与审计"]
```

## 打开并试用

1. Windows 版解压整个 ZIP 后双击 `Dynamic Ontop Studio.exe`。任务栏和通知区使用 Dynamic Ontop Studio 图标。Linux 版从应用菜单打开 **Dynamic Ontop Studio**。
2. 在左侧 **项目**中添加本地项目文件夹，再点击项目名称旁边的 **动态本体**。试用设备维保示例时，添加应用数据目录下的 `Maintenance example` 文件夹，然后选中 Pump P-17 查看场站、服务商和属性。
3. 工作台自动读取该项目根目录的 `dyontop.json`。现有项目可以在 **项目配置**中指定已有文件，也可以通过 **关联工作区 ZIP** 选择项目内的 Studio ZIP。项目根目录下已有的 `workspace.zip` 可直接使用。
4. 在项目的 **Chat UI** 中选择本机 Codex。聊天工具使用其启动目录里的项目配置，也可在 **Settings → MCP servers** 中用 `dyontop agent mcp --project <项目根目录> --import-dir <资料目录>` 指定项目和资料目录。 [工作区工具](14-agent-workspace.md) · [混合数据源](15-mixed-sources.md)

## 项目配置

`dyontop.json` 使用版本 1。文件路径相对于项目根目录，`workspace` 和各个 `files` 字段可按需填写。关联 ZIP 时，单独配置的文件覆盖 ZIP 中对应的内容。

```json
{
  "schemaVersion": 1,
  "workspace": "ontology/workspace.zip",
  "actionEndpoint": "https://actions.example.org",
  "files": {
    "ontology": "ontology/model.ttl",
    "mapping": "ontology/read.obda",
    "jdbc": "ontology/database.properties",
    "facts": "ontology/facts.nq",
    "definitions": "ontology/actions.ttl",
    "writes": "ontology/writes.yaml",
    "workflows": "ontology/workflows.yaml",
    "server": "ontology/server.properties",
    "identities": "ontology/callers.properties",
    "query": "ontology/query.rq",
    "business": "ontology/business.json"
  }
}
```

在 **动态本体 → 项目配置** 中保存路径，再用对应行的编辑按钮查看或修改文件内容。应用内输入的 JDBC 密码、Action 令牌和部署密钥用于当前项目会话。发布服务仍由操作者手动启动。项目配置也可随项目一同版本管理。

## 查询、导入和启动服务

- **资料导入**识别目录里的本体、映射、数据库连接和资料。发生文件选择冲突时，先在界面选择对应文件，再把结果保存为新的工作区 ZIP。
- **SPARQL 查询**对当前工作区提供代码编辑器、查询结果和 SQL 计划。支持 SELECT、ASK、CONSTRUCT 和 DESCRIBE。运行查询使用现有 Ontop 引擎。
- **服务管理**可启动当前工作区的标准 Ontop SPARQL endpoint，或使用现有 `server.properties` 启动 Dynamic Ontop Action 服务。两项服务都在本机选用可用端口。界面显示连接地址，并提供停止按钮。
- 动态本体服务以部署文件为基础，优先使用项目清单指定的本体、读写映射、身份和工作流。其余部署文件路径相对于部署文件所在目录，也应位于项目中。启动后输入访问令牌，便可回到对象视图预检和执行动作。Studio 为本地部署保留独立密钥，也可在启动时输入已有密钥。 [部署和 Action 契约](09-configured-workflows.md)

Agent 可按现有权限生成配置草稿、查询本体、预览导入、编写 Action 草稿和执行预检。实际提交使用已有 Action 服务和人工确认，回执仍从事务审计读取。

Studio 使用自己的应用标识、配置、项目和缓存。Windows 的设置、会话、快捷键和 MCP 配置位于 `%APPDATA%\Dy-Ontop Studio`，后台运行库位于 `%LOCALAPPDATA%\Dy-Ontop Studio`。Linux 的安装目录为 `/opt/dyontop-studio`（包名 `dyontop-studio`），设置位于 `${XDG_CONFIG_HOME:-~/.config}/Dy-Ontop Studio`，示例和项目默认位于 `${XDG_DATA_HOME:-~/.local/share}/dyontop-studio`。Studio 内部 MCP 注册表位于 `<profile>/mcp-servers/.dyontop/bot-tools.json`（首次启动自动迁移 Studio 自己配置目录下的旧 `.orca` 子目录，不触碰宿主 `~/.orca`）。CLI 启动、账户复用和 MCP 配置限定在 Studio 及其工作区，不注入 `ORCA_*` 或 `orca` `PATH` shim，原版 Orca 可并行运行。

## 构建方式

Windows 打包使用 MSVC 和 Rust 的 `x86_64-pc-windows-msvc` 工具链，重建随包提供的命令行启动器 `dyontop-studio-cli.exe`。固定版本和各平台原始安装包的校验值记录在 [upstream.json](../../build/distribution/src/desktop-shell/upstream.json)。[上游补丁](../../build/distribution/src/desktop-shell/upstream-orca.patch)接入 Studio 工作台并设置完全隔离的应用身份、进程命名、数据目录与环境变量防火墙。Bot、会话恢复和模型选择继续由上游原生实现提供。

```sh
orca_source=$(mktemp -d)
git clone --branch v1.4.316 --depth 1 https://github.com/stablyai/orca.git "$orca_source"
git -C "$orca_source" apply "$PWD/build/distribution/src/desktop-shell/upstream-orca.patch"
cp build/distribution/src/desktop/studio-icon.png "$orca_source/resources/dyontop-studio.png"
mkdir -p "$orca_source/src/renderer/src/components/dyontop"
(cd build/distribution/src/desktop-shell/renderer && find . -type f \( -name '*.ts' -o -name '*.tsx' \) -exec install -D -m 0644 {} "$orca_source/src/renderer/src/components/dyontop/{}" \;)
(cd "$orca_source" && pnpm install --frozen-lockfile --ignore-scripts)
(cd "$orca_source" && pnpm run build:packages && node config/scripts/cli-build/build-cli.mjs && node config/scripts/cli-build/verify-cli-bin.mjs --fix-executable --fix-package-json)
(cd "$orca_source" && pnpm run build:electron-vite --mode production)
npm ci --prefix build/distribution/src/desktop-shell
gh release download v1.4.316 --repo stablyai/orca --pattern orca-ide_1.4.316_amd64.deb
./mvnw -B -ntp -Pdy-ontop -pl build/distribution -am -Dmaven.test.skip=true package
python3 -B build/distribution/src/desktop-shell/package-desktop.py \
  --orca-asset orca-ide_1.4.316_amd64.deb --source "$orca_source" \
  --distribution build/distribution/target/dyontop-5.6.0-SNAPSHOT.zip \
  --jdk "$JAVA_HOME" --version '0.1.0~preview.17' --output dyontop-studio-linux-x64.deb
```

Linux 安装包使用 Debian 的安装和卸载机制。Windows 便携构建用 MSVC 编译带有 Dynamic Ontop 图标和版本资源的启动程序，将上游运行库装入独立的 `runtime` 目录。下载更新通过 Dynamic Ontop Releases。

## 独立 Web 服务模式

除桌面安装包外，Dynamic Ontop Studio 支持通过无 Electron 的 `orcad` 运行时直接提供浏览器工作台：

- 浏览器与 `orcad` 间的所有请求（含动态本体工作台 `dyontop.ontology`）复用同一套 **E2EE WebSocket RPC** 通道、每设备密钥认证和撤销机制，无需额外暴露未加密 HTTP 管理 API。
- 配对链接采用不含自定义 `orca://` 协议的裸 `base64url` 载荷（`http://<host>:<port>/web-index.html#pairing=<base64url>`）；当浏览器访问地址的端口与配对载荷一致且载荷主机为 `0.0.0.0` / `127.0.0.1` / `localhost` 时，前端自动改写为当前页面的主机名，以便同一链接在局域网/VPN 与 SSH 本地转发之间无缝使用。
- Web 模式复用纯 Node 的 `studio-engine-init.cjs` 与 `workbench-service.cjs`（`DYONTOP_ENGINE_DIR`、`DYONTOP_SHELL_DIR`），不调用服务端原生弹窗；项目 ZIP 选择、资料目录预览/导入和动作执行确认改用浏览器内对话框完成，`open` / `preview-import` / `import-workspace` 均强制 `realpath` 项目边界校验（外部资料目录须由 `DYONTOP_ALLOW_IMPORT_ROOT` 显式授权），`apply` 仍须经人工确认（`confirmed: true`）。
- 建议通过 `--bind 0.0.0.0 --port 28762 --refuse-public --web-client-root <web-dir>` 启动（仅接受回环、私有 LAN 和 Tailscale 来源），并使用独立的 `DYONTOP_STUDIO_PROFILE` 与 `DYONTOP_STUDIO_DATA` 目录与宿主机其它实例隔离。
