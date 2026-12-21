# 在项目里用 CLI 和 Agent 操作 Dy-Ontop

从「创建项目」开始，实录展示资料识别、版本回溯、界面引导、本体图谱、MCP 工具调用和软件内的 Action 审计。 [观看开发版 Agent 导览](https://raw.githubusercontent.com/VKG-Is-All-You-Need/dy-ontop/refs/heads/dy-ontop/studio/docs/dy-ontop/assets/dy-ontop-studio-agent-zh.mp4)

## 两个桌面入口

日常可以在 **接入工作区** 和 **业务本体图谱** 里直接操作。想从业务目标开始时，点侧栏的 **问 Agent**，或按 **Ctrl+5**（macOS 用 **⌘5**）。例如「导入这个文件夹里的预约资料」「用预约和房间生成图谱」或「审阅 75 号预约，时长 45 分钟」。内置助手处理这些常见任务。把助手切换为 **已配置的 AI CLI** 时，由选定的 CLI 理解请求，再调用同一套工作区能力。导入只整理已选的文件。审阅已发布 Action 时，Agent 会打开带出对象和已识别参数的表单，提交前确认。

可以在 Agent 入口选择一个工作区 ZIP、DuckDB 文件，或放有本体、映射和连接配置的文件夹。助手识别文件后会显示导入草稿和下一步，若有多个同类文件则请你选择。点 **打开常规工作区** 可以沿用同一份草稿手动配置。

## 新建项目与回溯

首次打开开发版会进入 **问 Agent**。说「创建项目『排练预约』」，选择保存位置即可。Studio 会为新建、导入、生成图谱和保存的业务配置记录本体与配置快照。用表单修改本体或暂存 Action 草稿时也会记录。随时可以说「保存版本」。

说「查看项目版本」，或点侧栏的 **版本与审计**，选中一版即可查看它的本体、映射和 Action 配置有哪些变化。说「恢复上一版」，或从列表选择任意一个保存版本并确认，即可打开新草稿。当前未保存的有效配置也会保留成一个版本。开启重新打开工作区时，Studio 会恢复项目页及其内置历史。

在同一页切换到 **Action 审计**，或直接说「查看操作审计」。你也可以点执行成功后的 **查看审计详情**，按同一个执行 ID 跳到记录。执行人、目标对象、Action 发布版本、前后对象版本和失败原因由发布服务在当前身份的权限范围内提供。

Studio 默认使用随项目保存的内置版本记录。已安装 Git 时，说「用 Git 记录版本」可将当前和后续配置快照镜像到项目内的独立 Git 仓库。项目可在 **问 Agent** 中通过「打开项目」重新打开。

命令行用 `dyontop agent create --project ./rehearsals` 创建项目，用 `dyontop agent versions --project ./rehearsals` 和 `dyontop agent version --project ./rehearsals --revision previous` 查看时间线和变更。用 `dyontop agent restore-version --project ./rehearsals --revision previous --confirm` 将旧配置保存为新版本。传入 `--out restored.zip` 可单独导出选中的版本。直接传入 Studio 项目目录时，`dyontop workspace` 与 MCP 使用启动时最新的项目版本。

## 让 Agent 指给你看

问「指给我看怎么导入」「图谱搜索在哪里」或「回执在哪里」，Agent 会在对应控件旁显示带箭头的提示。如果有几条说明，可以点 **下一条** 逐处查看，按 **Esc** 关闭。也可以说「给导入入口加个提示『先选择本体导出的文件夹』」，让第一条气泡带上这段说明。使用已配置的 AI CLI 时，提示内容会根据你描述的目标生成，并绑定到 Studio 注册的控件。

## Codex 项目 Bot

打开自己的业务工作区或采购示例，然后从 **Agent 工作区** 点 **打开 Codex 项目 Bot**。也可以在 **问 Agent** 的助手模式里选择 **Codex 项目 Bot**。Studio 自动识别本机的 Codex CLI，显示版本和登录状态。首次使用时通过官方 `codex login` 登录。 [Codex CLI](https://github.com/openai/codex)

可以问「哪些采购单受暂停供货的影响」或「检查这条预约能否确认」。Bot 通过当前工作区的 stdio 工具探索对象和关系、查询已授权的审计、预检发布的 Action。需要处理业务时，回复会给出可点击的 **在 Studio 审阅动作**。正式提交继续使用对象、参数和业务规则的确认表单。

```sh
dyontop agent codex-status
dyontop agent bot --project . --goal '找出不能审批的采购单，并说明原因'
```

命令行 Bot 使用已关联项目或 `--workspace` 选定的 ZIP。数据库需要密码时，继续使用 `DYONTOP_JDBC_PASSWORD`。Action 服务使用业务工作区中保存的地址或 `--endpoint`，授权来自 `DYONTOP_ACTION_TOKEN`。

Studio 让 Codex 自然发现临时会话目录中的 `.agents/skills/dyontop-bot/SKILL.md`，由单次 `-c` 参数登记本地 stdio 工具。全局 `config.toml`、个人 Skill 和其他项目保留原有设置。桌面会话沿用当前数据库连接与 Action 授权，本地工具进程读取会话上下文，Codex 收到任务和工具结果。请求完成后清理会话目录。接入沿用 Orca 按工作区限制 Skill 范围、核验提供者能力和交还人工判断的做法。启动只使用官方 CLI 文档提供的会话选项、配置项和 stdio MCP。 [Codex Skill 发现规则](https://developers.openai.com/codex/skills/) · [Codex MCP 配置](https://developers.openai.com/codex/mcp/) · [Orca 项目配置隔离](https://github.com/stablyai/orca/blob/5052fabcaf5f09b5ce1f3bece8f25e68f1559787/src/main/codex/structured/catalog/codex-project-config-isolation.ts) · [Orca Bots](https://github.com/stablyai/orca/blob/5052fabcaf5f09b5ce1f3bece8f25e68f1559787/docs/site/content/docs/bots/index.mdx)

## 保存和复用业务 Skill

在 **AI Action 草稿审阅** 或已发布 Action 的表单里点 **保存为业务 Skill**。Studio 从当前 Action 带出名称、对象类型和版本，并填一个可编辑的使用场景。第一次保存时选择目录创建 Studio 项目。勾选 Claude Code 后，同一个 Skill 也会写到此项目的 `.claude/skills/`。

下次打开同一项目，在 **问 Agent** 中点 **业务 Skill**，也可以说「使用业务 Skill」或从 **工具** 菜单打开。选中 Skill 后，Studio 检查当前发布目录，再让你选择这次要处理的对象。输入本次参数后，常规表单会重新预检规则并等待确认。提交后的业务变化和审计回执沿用当前工作区的 Action 服务。由草稿保存的 Skill 可在对应 Action 发布后使用。Action 版本变化时，可以从新表单保存一份新 Skill。

Skill 使用项目内 `.agents/skills/dyontop-business-…/SKILL.md`。文件的 `description` 描述使用时机，`metadata` 保存本体别名、Action API 名、对象类和预期版本。当次对象、参数、凭据和执行 ID 由正常业务会话处理。用 `dyontop agent business-skills --project .` 可读取项目目录。通过 **打开 Agent CLI** 从该项目启动时，支持 Agent Skills 的客户端可按其项目发现规则读取文件。 [打开 Agent CLI](13-ai-cli.md#打开-agent-cli)

格式沿用 Agent Skills 规范。使用场景和业务步骤参考 Anthropic 的 Skill Creator。项目范围、冲突保护和写入路径沿用 Studio 已接入的 Orca 项目 Skill 机制。Foundry SDK 把 Action 参数、验证选项和提交结果纳入同一个 Action 契约，Studio 复用自己的发布目录和预检入口。 [Agent Skills 规范](https://github.com/agentskills/agentskills/blob/83021e2be457a9b6679148719c1f6074f0ad975e/docs/specification.mdx) · [Anthropic Skill Creator](https://github.com/anthropics/skills/blob/c82f95bc9d46711013adb11f692bcd915f559ce0/skills/skill-creator/SKILL.md) · [Orca 安装预览](https://github.com/stablyai/orca/blob/5052fabcaf5f09b5ce1f3bece8f25e68f1559787/src/main/skills/install/skill-install-preview.ts) · [Foundry Python SDK](https://github.com/palantir/foundry-platform-python/blob/00689d4ef4b067438694b2f273ed33927012b357/foundry_sdk/v2/ontologies/action.py)

## 连接自己的 Agent

在 Studio 侧栏打开 **Agent 工作区**，或按 **Ctrl+4**（macOS 用 **⌘4**）。选择你打开 AI CLI 时所在的项目目录，选择 Skill 安装位置，预览文件，再点 **接入项目 Skill**。可以从同一页复制可运行的终端命令、草拟 Action，或从数据库生成 VKG。工作区顶部的外观菜单可以即时切换浅色、深色和跟随系统。

| 接入方式 | 使用入口 |
| --- | --- |
| 命令行 | 启动 Codex、Claude Code、Gemini CLI 或 OpenCode 时使用该项目目录，也可直接运行 `dyontop workspace`。 |
| MCP | 在当前项目的客户端配置中启动 `dyontop agent mcp`，用 stdio 查本体、查实时对象和预检 Action。 |
| 桌面助手 | 在 Studio 中描述目标，复用现有的 AI CLI 或 JSON stdio 适配器生成结构化草稿。 [助手操作指南](13-ai-cli.md) |
| 服务 API | 通过现有 Ontop SPARQL endpoint 读取，通过 Action 服务访问发布目录、执行和审计。 [SPARQL 配置](10-cli-and-duckdb.md#加载自己的本体和映射) · [Action 和工作流 API](09-configured-workflows.md) |

桌面发行包的命令行程序与 Studio 使用同一套内置 Java。Linux 在 `Dy-Ontop Studio/bin/dyontop`，macOS 在 `Dy-Ontop Studio.app/Contents/MacOS/dyontop`，Windows 在 `Dy-Ontop Studio.exe` 旁边的 `dyontop.exe`。可直接使用 Studio 复制的命令。需要启动 SPARQL endpoint 或发布 Action 服务时，从完整 CLI 发行包运行 `dyontop endpoint` 或 `dyontop action`。 [完整 CLI 发行包](10-cli-and-duckdb.md)

## 项目内安装和解除

你也可以将已导出的 Studio ZIP 放进项目，然后在目录下操作。

```sh
dyontop agent preview --project . --provider both
dyontop agent install --project . --provider both --workspace workspace.zip
dyontop agent status --project .
dyontop workspace info
```

| 文件 | 用途 |
| --- | --- |
| `.agents/skills/dyontop-workspace/SKILL.md` | Codex、Gemini CLI、OpenCode 使用的项目 Skill，对应 `--provider shared`。 |
| `.claude/skills/dyontop-workspace/SKILL.md` | Claude Code 使用的项目 Skill，对应 `--provider claude`。 |
| `.dyontop/agent.json` | 保存相对 ZIP 路径、Skill 位置和文件校验值。可识别本机启动器时也保存它的位置，供未配置 PATH 的 CLI 使用。 |
| `.dyontop/agent.lock` | 为空，用于防止两个进程同时变更项目关联。 |
| `.dyontop/workspace.zip` | 从 Studio 接入时生成的配置快照，包含本体和映射。CLI 可绑定一个现有项目 ZIP。 |

`--provider both` 同时使用两个项目目录。安装会拒绝用户主目录、个人 CLI 配置目录、链接目录和已有文件冲突。在 Studio 中，目录已有快照时会提示确认复用。快照里携带已有连接描述，JDBC 密码和初始化脚本会移除。连接时用 `DYONTOP_JDBC_PASSWORD` 提供本次会话的 JDBC 密码。操作服务使用显式传入的 `--endpoint` 和会话环境中的 `DYONTOP_ACTION_TOKEN`。

`dyontop agent detach --project .` 移除关联文件和内容仍匹配的 Skill。项目 ZIP、用户编辑过的 Skill、原有设置文件和数据库保留。安装和解除的写入范围是选中的项目。Orca 分别定义了安装目标、写入预览和提供者路径。Studio 沿用这一项目级组织方式。 [Orca 安装目标](https://github.com/stablyai/orca/blob/7922f6f77b9e7f284f32427bffdbfb2ac43133ff/src/main/skills/install/skill-install-destinations.ts) · [Orca 写入预览](https://github.com/stablyai/orca/blob/7922f6f77b9e7f284f32427bffdbfb2ac43133ff/src/main/skills/install/skill-install-preview.ts) · [Orca 提供者目录](https://github.com/stablyai/orca/blob/7922f6f77b9e7f284f32427bffdbfb2ac43133ff/src/shared/skills/installation/skill-install-providers.ts)

## CLI 能力

`dyontop workspace capabilities` 返回带版本的 JSON 命令目录。用 `dyontop workspace <命令> --help` 查看选项。从关联目录运行时会使用当前项目。也可显式传入 `--project /path/to/project` 或 `--workspace /path/to/workspace.zip`。命令结果使用 stdout，诊断日志使用 stderr，失败会返回非零退出码。

| 任务 | 命令 |
| --- | --- |
| 识别和导入已有资料 | `import-preview`、`import`、`configure` |
| 管理 JDBC 驱动 | `drivers`、`install-driver --confirm` |
| 总览本体和实时对象 | `info`、`schema`、`graph`、`objects`、`object`、`neighbors` |
| 检查数据与映射 | `tables`、`table`、`query`、`plan`、`validate` |
| 创建与编辑 | `build-vkg`、`edit-model`、`draft-action`，输出到新的 Studio ZIP |
| 查发布目录和审阅 Action | `action-types`、`catalog`、`suggest`、`preflight` |
| 提交与查询 | `apply`、`receipt`、`history` |
| 已发布 Agent 和自动化 | `agent-plan`、`agent-confirm`、`automation-runs` |

从一组已有文件开始时，先看被识别的文件名和用途，再在同一目录创建一份新的 ZIP。导入可以识别本体、OBDA 或 R2RML、JDBC 配置、DuckDB、Action 定义和写映射、工作流以及 Studio ZIP。遇到同类文件冲突时可以显式选择，例如 `--sources '{"ontology":"rooms.ttl","mapping":"read.obda"}'`。如果资料只有数据库连接，导入后可以先查表再生成 VKG。

```sh
dyontop workspace import-preview --import-dir ./inputs
dyontop workspace import --import-dir ./inputs --save-as draft.zip
dyontop workspace schema --workspace ./inputs/draft.zip
```

例如从 JDBC 主键和外键生成排班图，查看对象连接后加上一个新的业务类型。命令中的表名取自 `tables`，类 IRI 取自 `schema`。连接新数据库时，`tables`、`table` 和 `build-vkg` 都接受 `--jdbc-file database.properties`。

```sh
dyontop workspace tables --jdbc-file database.properties
dyontop workspace table --jdbc-file database.properties --table app.bookings
dyontop workspace build-vkg --jdbc-file database.properties --tables app.bookings,app.rooms --name "Rehearsal scheduling" --out scheduling.zip
dyontop workspace schema --workspace scheduling.zip
dyontop workspace graph --workspace scheduling.zip
dyontop workspace edit-model --workspace scheduling.zip --kind OBJECT --name "Cancellation notice" --out model-draft.zip
```

`draft-action --table app.bookings --spec action-draft.json --out action-draft.zip` 使用 [AI 助手的结构化状态流转契约](13-ai-cli.md#cli-接口) 生成草稿。技术审核后，可通过已有 Action 服务发布。

## 从预检到执行

先在命令环境里设置对应服务的 `DYONTOP_ACTION_TOKEN`。下面以已发布的 `confirmBooking` 为例，`inputs.json` 内容是 `{"booking":75,"duration":45}`。

```sh
dyontop workspace catalog --endpoint http://127.0.0.1:8090
dyontop workspace preflight --endpoint http://127.0.0.1:8090 \
  --ontology bookings --action confirmBooking --inputs inputs.json --out review.json
dyontop workspace apply --endpoint http://127.0.0.1:8090 --review review.json --confirm
dyontop workspace receipt --endpoint http://127.0.0.1:8090 --id EXECUTION_ID
```

预检返回当前规则判定，并带出 Action 修订版本和可用的对象行版本。审阅后用独立的 `apply --confirm` 提交。重试复用同一审阅文件和幂等键。服务按调用者身份、Action 修订版本和对象版本重新检查，成功后写入审计。版本冲突或前置条件失败时，服务返回对应错误。通过 `receipt` 和 `history` 核对记录时，`action_history` 角色可读取本人记录，`action_auditor` 角色可读取当前租户中的记录。

## MCP stdio

在 MCP 客户端的项目设置中，填写 `dyontop` 可执行文件的绝对路径与参数 `["agent","mcp","--project","/absolute/path/to/project"]`。需要发布目录或预检时，在启动参数里追加可信服务的 `--endpoint URL`，并通过进程环境提供本次会话的凭据。

从未导入的资料起步时，启动 `dyontop agent mcp --import-dir ./inputs`。客户端可以先调用 `workspace_import_preview`，再用 `workspace_import` 将选中的资料组装到新的 ZIP。成功后同一会话会使用新草稿。这个入口也开放 `workspace_build_vkg`、`workspace_edit_model`、`workspace_draft_action` 和 `workspace_configure`。每次生成可填写一个未被占用的 `save-as` 文件名，输出位置固定在启动时选定的目录。已发布动作由 MCP 预检，正式提交使用桌面审阅或 CLI 的 `apply --confirm`。

## 验收覆盖

原生界面验收覆盖主题切换、项目目录选择、资料导入、版本对比与回溯、技能预览与解除。Linux 原生界面、CLI 与 MCP 用独立的 PostgreSQL 预约库验证实际关系、VKG 与 Action 草稿、预检、幂等重试、执行回执和数据库审计。 [桌面验收源码](../../build/distribution/src/test/dyontop_desktop/DesktopSmokeAgent.java) · [实库验收源码](../../build/distribution/src/test/dyontop_desktop_booking.py)

`dyontop_desktop_booking.py --codex-bot` 使用 CLI 协议夹具启动真实的原生 stdio 工具，检查公开响应文件、旧版兼容提示、PostgreSQL 读取、Action 预检、拒绝跨工作区参数以及人工审阅交接。测试同时检查全局配置和业务记录。 [Codex 夹具](../../build/distribution/src/test/dyontop_desktop/codex_cli.py)
