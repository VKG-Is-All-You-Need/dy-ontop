# 在项目里用 CLI 和 Agent 操作 Dy-Ontop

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
| 总览本体和实时对象 | `info`、`schema`、`graph`、`objects`、`object`、`neighbors` |
| 检查数据与映射 | `tables`、`table`、`query`、`plan`、`validate` |
| 创建与编辑 | `build-vkg`、`edit-model`、`draft-action`，输出到新的 Studio ZIP |
| 查发布目录和审阅 Action | `action-types`、`catalog`、`suggest`、`preflight` |
| 提交与查询 | `apply`、`receipt`、`history` |
| 已发布 Agent 和自动化 | `agent-plan`、`agent-confirm`、`automation-runs` |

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

在 MCP 客户端的项目设置中，填写 `dyontop` 可执行文件的绝对路径与参数 `["agent","mcp","--project","/absolute/path/to/project"]`。需要发布目录或预检时，在启动参数里追加可信服务的 `--endpoint URL`，并通过进程环境提供本次会话的凭据。该进程固定使用启动时选定的工作区和服务地址，提供工具发现、对象和关系探索、校验、计划和预检。Action 提交和草稿写入由独立 CLI 命令提供。

## 验收覆盖

原生界面验收覆盖主题切换、项目目录选择、文件预览、安装和解除。Linux 原生 CLI 与 MCP 用独立的 PostgreSQL 预约库验证对象详情、实际关系、VKG 和 Action 草稿、发布目录、预检、幂等重试、执行回执和真实数据库审计。 [桌面验收源码](../../build/distribution/src/test/dyontop_desktop/DesktopSmokeAgent.java) · [实库验收源码](../../build/distribution/src/test/dyontop_desktop_booking.py)
