# Dy-Ontop Studio 桌面版

Dy-Ontop Studio 是基于 Orca v1.4.316 二次开发的 Electron 桌面软件。菜单、项目、标签页、拆分窗格、右键操作、Bot、Chat、模型选择器和会话记录沿用 Orca。Studio 提供自己的名称、图标和动态本体工作台。主进程、预加载和渲染器从固定源码提交构建，上游 MIT 许可随软件安装。 [Orca v1.4.316](https://github.com/stablyai/orca/tree/2c4d6387ff75d332e5c5189f6b1e575cd877dfef)

```mermaid
flowchart LR
    Workbench["动态本体工作台"] --> Workspace
    Desktop["Orca 桌面与 Bot"] --> Provider["Orca 原生提供者与官方 CLI"]
    Provider --> Tool["Orca 本机 MCP"]
    Tool --> Workspace["Dy-Ontop Java 工作区工具"]
    Workspace --> Ontop["Ontop 本体与查询"]
    Workspace --> Actions["已发布的 Action 预检"]
    Operator["操作者明确确认"] --> Service["Action 服务、PostgreSQL 事务与审计"]
```

## 打开并试用

1. Windows 版解压整个 ZIP 后双击 `Dy-Ontop Studio.exe`。Linux 版从应用菜单打开 **Dy-Ontop Studio**。点击标题栏的 **动态本体**，试用设备维保示例。选择 Pump P-17 可查看场站、服务商和对象属性。
2. 点击 **打开工作区**可加载自己的 Dy-Ontop ZIP。图中的对象和关系从工作区读取。连接已发布的 Action 服务后，选中节点即可查看对应动作、填写所需参数并预检。点击执行后，核对系统确认框中的动作和服务地址。成功时界面显示回执并刷新图谱。
3. 在 **Chat UI** 的 Agent 选择器中选择本机 Codex。账号和模型可从原生控件管理。
4. 在 Chat 输入「用 dyontop 打开设备维保示例。P-17 在哪个场站？PDF 和 Word 为哪些关系提供了证据？」工具会读取随包提供的 RDF、本体、PDF 和 DOCX。**New bot** 创建的 Bot 启用 **Host MCP servers** 后也能调用这些工具。
5. 要在聊天中使用自己的工作区，添加一个文件夹项目，再在 **Settings → MCP servers** 注册 `dyontop agent mcp`，将 `--workspace` 指向对应 ZIP，并用 `--import-dir` 指定资料目录。 [工作区工具](14-agent-workspace.md) · [混合数据源](15-mixed-sources.md)

## 查询、导入和启动服务

- **资料导入**识别目录里的本体、映射、数据库连接和资料。发生文件选择冲突时，先在界面选择对应文件，再把结果保存为新的工作区 ZIP。
- **SPARQL 查询**对当前工作区提供代码编辑器、查询结果和 SQL 计划。支持 SELECT、ASK、CONSTRUCT 和 DESCRIBE。运行查询使用现有 Ontop 引擎。
- **服务管理**可启动当前工作区的标准 Ontop SPARQL endpoint，或使用现有 `server.properties` 启动 Dy-Ontop Action 服务。两项服务都在本机选用可用端口。界面显示连接地址，并提供停止按钮。
- 动态本体服务沿用部署文件里的本体、读写映射、身份和工作流配置。启动后输访问令牌，便可回到对象视图预检和执行动作。Studio 为本地部署保留独立密钥，也可在启动时输入已有密钥。 [部署和 Action 契约](09-configured-workflows.md)

启动 Studio 时可用 `--dyontop-workspace=绝对路径.zip` 和 `--dyontop-deployment=绝对路径.properties` 预选文件。服务由界面中的启动按钮开启。

Agent 可按现有权限生成配置草稿、查询本体、预览导入、编写 Action 草稿和执行预检。实际提交使用已有 Action 服务和人工确认，回执仍从事务审计读取。

Studio 使用自己的应用标识、配置、项目和缓存。Windows 的设置、会话、快捷键和 MCP 配置位于 `%APPDATA%\Dy-Ontop Studio`，后台运行库位于 `%LOCALAPPDATA%\Dy-Ontop Studio`。Linux 的设置位于 `${XDG_CONFIG_HOME:-~/.config}/Dy-Ontop Studio`，示例和项目默认位于 `${XDG_DATA_HOME:-~/.local/share}/dyontop-studio`。首次运行注册 Studio 自己的本机工具。后续启动保留已保存的配置和资料。CLI 启动、账户复用和 MCP 配置限定在 Studio 及其工作区，原版 Orca 可并行运行。

## 构建方式

固定版本和各平台原始安装包的校验值记录在 [upstream.json](../../build/distribution/src/orca/upstream.json)。[上游补丁](../../build/distribution/src/orca/orca-desktop.patch)接入 Studio 工作台并设置应用的身份及数据目录。Bot、会话恢复和模型选择继续由上游原生实现提供。

```sh
orca_source=$(mktemp -d)
git clone --branch v1.4.316 --depth 1 https://github.com/stablyai/orca.git "$orca_source"
git -C "$orca_source" apply "$PWD/build/distribution/src/orca/orca-desktop.patch"
cp build/distribution/src/desktop/studio-icon.png "$orca_source/resources/dyontop-studio.png"
mkdir -p "$orca_source/src/renderer/src/components/dyontop"
cp build/distribution/src/orca/renderer/*.tsx "$orca_source/src/renderer/src/components/dyontop/"
(cd "$orca_source" && pnpm install --frozen-lockfile --ignore-scripts)
(cd "$orca_source" && pnpm run build:electron-vite --mode production)
npm ci --prefix build/distribution/src/orca
gh release download v1.4.316 --repo stablyai/orca --pattern orca-ide_1.4.316_amd64.deb
./mvnw -B -ntp -Pdy-ontop -pl build/distribution -am -Dmaven.test.skip=true package
python3 -B build/distribution/src/orca/package-desktop.py \
  --orca-asset orca-ide_1.4.316_amd64.deb --source "$orca_source" \
  --distribution build/distribution/target/dyontop-5.6.0-SNAPSHOT.zip \
  --jdk "$JAVA_HOME" --version '0.1.0~preview.16' --output dyontop-studio-linux-x64.deb
```

Linux 安装包使用 Debian 的安装和卸载机制。Windows 便携构建用 MSVC 编译带有 Dy-Ontop 图标和版本资源的启动程序，将上游运行库装入独立的 `runtime` 目录。下载更新通过 Dy-Ontop Releases。
