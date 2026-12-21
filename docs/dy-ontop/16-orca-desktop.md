# Orca 桌面版

Dy-Ontop Studio 使用 Orca v1.4.316 的 Electron 桌面端。菜单、项目、标签页、拆分窗格、右键操作、Bot、Chat、模型选择器和会话记录沿用 Orca 的实现。打包保留上游发布包的渲染和预加载文件，并从固定源码提交构建主进程。上游 MIT 许可随软件安装。 [Orca v1.4.316](https://github.com/stablyai/orca/tree/2c4d6387ff75d332e5c5189f6b1e575cd877dfef)

```mermaid
flowchart LR
    Desktop["Orca 桌面与 Bot"] --> Provider["Orca 原生提供者与官方 CLI"]
    Provider --> Tool["Orca 本机 MCP"]
    Tool --> Workspace["Dy-Ontop Java 工作区工具"]
    Workspace --> Ontop["Ontop 本体与查询"]
    Workspace --> Actions["已发布的 Action 预检"]
    Operator["操作者明确确认"] --> Service["Action 服务、PostgreSQL 事务与审计"]
```

## 打开并试用

1. 打开桌面应用，首次设置选择 **Chat UI**。在 Orca 的 Agent 选择器中选择本机 Codex。账号和模型可从原生控件管理。
2. 在 Chat 输入「用 dyontop 打开设备维保示例。P-17 在哪个场站？PDF 和 Word 为哪些关系提供了证据？」工具会读取随包提供的 RDF、本体、PDF 和 DOCX。
3. 在 Orca 的 **New bot** 中创建专用 Bot。给 Bot 启用 **Host MCP servers** 后，Bot 才能调用工作区已有的工具。聊天和 Bot 可从 Orca 的侧栏切换。
4. 要处理自己的数据，从 Orca 添加一个文件夹项目，再通过 **Settings → MCP servers** 为该项目注册现有的 `dyontop agent mcp`，将 `--workspace` 指向相应快照，并用 `--import-dir` 指定资料目录。数据库和图谱端点接入沿用 Dy-Ontop 工作区工具。 [工作区工具](14-agent-workspace.md) · [混合数据源](15-mixed-sources.md)

Agent 可按现有权限生成配置草稿、查询本体、预览导入、编写 Action 草稿和执行预检。实际提交使用已有 Action 服务和人工确认，回执仍从事务审计读取。

Studio 使用独立的 Orca 配置、项目和数据目录。包内启动器在初次运行时提供本机 MCP 配置，并保留已有工具配置和资料。Codex 账号接入沿用 Orca 的提供者。Studio 为该发行包关闭了系统级 Hook 写入、后台 CLI 升级和 Codex 全局配置回写。

## 构建方式

固定版本和各平台原始安装包的校验值记录在 [upstream.json](../../build/distribution/src/orca/upstream.json)。[上游补丁](../../build/distribution/src/orca/orca-desktop.patch)只处理安装隔离、账号配置写入边界和发行更新。应用启动、会话恢复、模型菜单、工具调用和 Bot 的源码取自同一个上游版本。

```sh
orca_source=$(mktemp -d)
git clone --branch v1.4.316 --depth 1 https://github.com/stablyai/orca.git "$orca_source"
git -C "$orca_source" apply "$PWD/build/distribution/src/orca/orca-desktop.patch"
(cd "$orca_source" && pnpm install --frozen-lockfile --ignore-scripts)
(cd "$orca_source" && ORCA_ELECTRON_VITE_TARGET=main pnpm run build:electron-vite --mode production)
npm ci --prefix build/distribution/src/orca
gh release download v1.4.316 --repo stablyai/orca --pattern orca-ide_1.4.316_amd64.deb
./mvnw -B -ntp -Pdy-ontop -pl build/distribution -am -Dmaven.test.skip=true package
python3 -B build/distribution/src/orca/package-desktop.py \
  --orca-asset orca-ide_1.4.316_amd64.deb --source "$orca_source" \
  --distribution build/distribution/target/dyontop-5.6.0-SNAPSHOT.zip \
  --jdk "$JAVA_HOME" --version '0.1.0~preview.14' --output dyontop-studio-linux-x64.deb
```

Linux 安装包使用 Debian 的安装和卸载机制。Windows 便携构建复用同一上游源码和官方 Windows 载荷，通过 7-Zip 打包成可直接启动的应用目录。Orca 桌面预览从 Dy-Ontop Releases 获取更新。
