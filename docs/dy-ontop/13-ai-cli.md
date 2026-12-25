# 用 AI CLI 辅助建模

在桌面 Studio 的 **工具** 菜单里，可以用自然语言创建虚拟知识图谱或草拟 Action。Studio 会从 PATH 和常见的本机安装位置发现 Codex、Claude Code 和 Gemini CLI，也可以为每种 CLI 浏览选择可执行文件。Studio 记住所选提供者和路径，认证沿用对应 CLI 的账号登录。

## 打开 Agent CLI

1. 在 **问 Agent** 顶部点 **打开 Agent CLI**，也可以从 **工具 → 打开 Agent CLI** 进入。
2. 选择 Claude Code、Codex、Antigravity (`agy`)、Gemini CLI 或 OpenCode。未检测到的工具可以重新检测、打开官网安装指南，或直接选择本机程序。**其他本机 CLI** 可以打开自己安装的工具。
3. 确认工作目录，然后点 **在终端打开**。如果当前工作区已经关联项目，默认使用项目目录。新工作区使用自己的本地目录，也可以临时选择另一目录。

会话用系统终端运行官方交互命令，登录使用 CLI 自带的流程。Studio 记住最近打开的提供者和所选路径。原生包里的 `dyontop` 只加入这个会话的 PATH，在项目目录下可以通过已有的项目 Skill 和 CLI 工具探索本体、校验草稿和预检 Action。共享的 CLI 设置由用户自行管理。 [项目 Skill 和 CLI](14-agent-workspace.md)

选择器借鉴 Orca 的 Agent 清单、检测状态、命令覆盖和启动目录。`agy` 使用公开的 CLI 入口。Codex 通过公开的 `--config` 选项使用 OpenAI 提供者和官方默认地址，交互进程沿用本机认证目录，过滤继承的代理变量和 Studio 会话令牌。 [Orca 选择器源码](https://github.com/stablyai/orca/blob/5052fabcaf5f09b5ce1f3bece8f25e68f1559787/src/renderer/src/components/tab-bar/create-entry/TabBarAgentPickerEntry.tsx) · [Antigravity 官方入门](https://antigravity.google/docs/getting-started?tab=cli) · [Codex CLI 命令引用](https://developers.openai.com/codex/cli/reference/)

## 从数据库创建 VKG

1. 在 **接入工作区** 填好 JDBC 连接。也可以打开内置采购图谱，再从菜单调用助手试用。
2. 点 **用 AI 创建虚拟知识图谱**，选主业务表和要联查的表。Studio 会先读取主键和外键。
3. 选 AI CLI，描述业务意图。例如「把预约、房间和使用关系整理成排班人员能理解的图谱」。
4. 审阅建议的对象类型名和关系名，点 **打开只读图谱**。Studio 在新工作区中连接原数据源展示真实对象和关系。工作区也可导出为 ZIP。

图谱的对象 IRI、读映射和关系来自数据库结构。AI 可以建议业务名称和说明。Studio 用 OWL 编辑逻辑应用建议，并通过 Ontop 连接实际读源验证新工作区。 [Studio 桌面工作区](11-studio.md#桌面工作区)

## 草拟一个状态流转 Action

1. 在已接入 PostgreSQL 的工作区，打开 **工具 → 用 AI 草拟 Action**。选择目标对象类型及对应的表。表需要租户键和业务键构成的主键、整型行版本及文本状态列。本体需要暴露对应字段。
2. 输入业务规则。例如「让 booking_editor 把预约从 REQUESTED 确认为 CONFIRMED」。
3. 在 **审阅草稿** 中确认目标、状态变化和执行角色。技术审核人员可展开动作定义与写映射。
4. 点 **暂存 Action 草稿**，然后在 **业务设计** 中选择 **导出草稿**。发布时按部署指南配置 Action 服务、读写连接、鉴权和审计，并执行发布前验收。在由 Studio 生成且目标身份匹配的图谱中，导出也包含可用于发布的工作流登记。

Studio 根据已校验的表与本体字段生成 SELECT 绑定、ASK、参数化 UPDATE 和行版本谓词。已有 Action 和策略会纳入合并校验，同名动作需换一个 API 名。确认草稿后进入正常的 Action 发布和执行流程。 [PostgreSQL Action 发布与工作流](09-configured-workflows.md)

## CLI 接口

| 提供者 | 会话调用 | 读取响应 |
| --- | --- | --- |
| Codex | 本地 `codex exec --json`，以只读配置从 stdin 接收请求 | Orca Bot 消息解析器读取最后一条已完成的 Agent 消息 |
| Claude Code | 本地 `claude --print`，使用 JSON 输出和空工具集 | JSON 的 `result` |
| Gemini CLI | 本地非交互模式，使用计划模式和 JSON 输出 | JSON 的 `response` |
| JSON stdio | 用户选定的本地可执行文件，从 stdin 接收 UTF-8 文本 | stdout 上的单个 UTF-8 JSON 对象 |

VKG 响应使用 `schemaVersion: 1`、`name` 和 `labels`。每项标签包含已有实体的 `iri`、`name` 和可选 `description`。Action 响应提供业务名、API 名、角色、起止状态及租户键、对象键、版本、状态的列与本体属性对照。适配器以程序退出码表示进程结果。自定义 JSON stdio 适配器把日志写入 stderr。 [应用中的参数和响应契约](../../studio/src/main/java/it/unibz/inf/ontop/studio/StudioAiDraft.java)

每次生成在临时目录中调用 CLI，页面可取消，也能在生成失败后改写需求并重试。传给提供者的是输入需求、选中的本体词汇，以及 Action 所需的表结构。数据库读取、权限与写入由 Studio 和已部署的服务处理。 [Codex 非交互模式](https://developers.openai.com/codex/noninteractive/) · [Claude Code CLI 引用](https://code.claude.com/docs/en/cli-reference) · [Gemini CLI 命令引用](https://github.com/google-gemini/gemini-cli/blob/main/docs/cli/cli-reference.md) · [Gemini CLI 非交互模式](https://github.com/google-gemini/gemini-cli/blob/main/docs/cli/headless.md)

Codex 由本机 `codex exec` 使用内置 OpenAI 提供者直接发起模型请求。Studio 过滤 `OPENAI_BASE_URL` 和代理环境变量，通过 `--ignore-user-config` 隔离模型和工具配置，认证沿用 CLI 已有的 `codex login`。Studio 在提交请求前用 `exec --help` 核验隔离和 JSON 事件选项，并用 `login status` 判断可确认的登录状态。`dyontop agent codex-status` 还会报告 CLI 版本。 [Codex CLI 命令引用](https://developers.openai.com/codex/cli/reference/) · [项目 Bot 与会话 Skill](14-agent-workspace.md#codex-项目-bot)

命令执行、Hook 和连接器控制采用公开的 `config.toml` 配置键。浏览器和桌面交互采用文档中的默认拒绝策略。Codex Bot 的模型输出由 `--output-schema` 约束，最终答复由 Orca 的事件解析器从 `--json` 输出中提取。问候语直接在 Studio 中回复。外部 CLI 的启动失败、确认未登录、超时和进程退出会在回复中分别显示。 [Codex 配置引用](https://developers.openai.com/codex/config-reference/) · [Codex 非交互输出](https://developers.openai.com/codex/noninteractive/)

Studio 原生包内含 Node.js，直接运行从 Orca 移植的子进程管理和 Bot 事件解析。仅使用独立 CLI ZIP 时，AI 相关命令使用系统上的 Node.js 22 或更高版本。Studio 负责向 Orca 运行层提供任务、已发现的 CLI 与项目范围，再校验业务回复和审阅入口。上游版本锁定在 `a7598f09b34db8dd3cad55acf69f08fe23e69cb0`，仓库包含生成脚本与 MIT 许可。 [Orca Process Host](https://github.com/stablyai/orca/tree/a7598f09b34db8dd3cad55acf69f08fe23e69cb0/src/packages/process-host) · [Orca Bot CLI 事件解析](https://github.com/stablyai/orca/blob/a7598f09b34db8dd3cad55acf69f08fe23e69cb0/src/cli/bot-orchestration-eval/bot-orchestration-eval-agent-stream.ts) · [Studio 构建脚本](../../studio/src/main/agent-process-host/build-bundle.sh)

## 与 Orca 接口的对应

| Orca 的接口 | Studio 中的用途 |
| --- | --- |
| CLI 目录与 `preflight.installedAgents` | 显示可选择的提供者，并在本机解析可执行文件 |
| 提供者能力探测 | 先核验已安装 Codex 公布的参数，再启动隔离会话 |
| 每个提供者独立的启动参数和会话能力 | 按各家公开的参数及响应适配同一套建模任务 |
| 由工作区绑定 Agent 启动上下文 | 把草稿绑定到发起操作的工作区及其快照 |

Studio 的建模会话把生成结果传给类型化草稿和现有的 Ontop、Action 校验。Orca 源码用于核对发现、能力探测和工作区隔离的职责边界。Studio 采用各提供者的公开 CLI 契约。 [Orca CLI 发现接口](https://github.com/stablyai/orca/blob/5052fabcaf5f09b5ce1f3bece8f25e68f1559787/src/cli/agents/installed-agents.ts) · [Orca Codex 版本探测](https://github.com/stablyai/orca/blob/5052fabcaf5f09b5ce1f3bece8f25e68f1559787/src/main/codex/structured/launch/codex-cli-freshness-probes.ts) · [Orca Skill 安装目标](https://github.com/stablyai/orca/blob/5052fabcaf5f09b5ce1f3bece8f25e68f1559787/src/main/skills/install/skill-install-destinations.ts)

## 验收

原生桌面测试使用实际 PostgreSQL 数据库和本地 JSON stdio 夹具。覆盖建议被拒绝后的重试、外键图谱创建、草稿导出与权限和版本校验。测试从独立服务部署导出的 Action，检查提交前后的业务记录和审计。 [桌面测试](../../build/distribution/src/test/dyontop_desktop_booking.py)

在有系统终端的 Linux 图形会话中，也可对原生包运行 `dyontop_desktop_smoke.py <桌面包> --agent-launcher`。测试以本地程序验证选择、真实终端输入输出、工作目录、会话 PATH 和进程环境。 [Agent 启动测试](../../build/distribution/src/test/dyontop_desktop_smoke.py)
