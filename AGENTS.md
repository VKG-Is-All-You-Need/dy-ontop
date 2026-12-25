# Dynamic Ontop 仓库开发指南

## 项目目标

Dynamic Ontop 基于 Ontop 的虚拟知识图谱与 OBDA 查询能力，引入可建模、可授权、可审计的业务 Action。Action 以业务本体中的目标类为语义锚点，用 SPARQL SELECT 绑定必要参数、用 ASK 判断前置条件，并执行显式映射中已审核的参数化 SQL。

[设计目录](docs/dy-ontop/README.md)记录源码基线、模块边界、Action 模型、事务和测试方案。后续改动涉及本体、映射、连接或公开接口时，先核对相关源码和设计。设计提案在架构评审后进入实现。

## 架构原则

- 保留现有 SPARQL、RDF4J、OWLAPI、CLI 和读映射格式的兼容性。通过显式启用的 Action API 暴露写入能力，保持依赖由 Action 指向 Ontop 查询模块。
- 复用 Ontop 的 RDF 项、查询工厂、改写与结果转换。业务写入集中在已发布的 Action 映射，使用类型化 JDBC 参数。动态输入只能进入值槽。
- 一个请求固定发布版本、身份上下文、目标和数据源。由事务协调器持有同一个 JDBC 连接，管理提交、回滚与资源回收。Action 查询语句的关闭只能释放查询资源。目标身份、并发版本和关键业务条件以 DML 谓词、数据库约束或适当的锁保护。
- 默认拒绝写入权限。认证、对象授权和审计需要覆盖正常入口。成功审计与业务写入同事务，未知提交结果通过持久记录核对。日志与历史按作用域和字段最小化。

## 开发规范

- Dynamic Ontop Studio 是基于固定版本 Orca 开发的独立桌面软件。菜单、项目视图、Chat、Bot 会话、模型与斜杠命令沿用上游。Studio 的动态本体工作台和 Java MCP 使用同一套工作区、Ontop 和 Action 服务。产品身份、系统注册、数据目录、缓存和全局 CLI 写入边界必须与 Orca 隔离。验收同时检查已有 Orca 配置、个人 CLI 配置和新工作区的实际内容。 [桌面架构](docs/dy-ontop/16-orca-desktop.md)
- 项目统一在 `dy-ontop/studio` 开发，以 `version5` 作为默认基线。需要更新默认分支时通过 PR 合并。设计、实现和测试按任务范围提交。源码分析和架构交付位于 `docs/dy-ontop/` 及本指南。
- 使用 Maven Wrapper，保持根 POM 的 Java 11 源码及目标级别，并兼顾 CI 的 JDK 11 和 17。第三方版本沿用 reactor 版本管理，新增模块应声明实际直接依赖。
- 沿用相关模块的命名、Guice 构造注入和资源管理惯例。优先用小范围增量接口复用查询代码。保持异常分类、失败原子性和正常入口的兼容性。
- 修改 Action 契约时同步处理版本、配置校验、兼容行为和文档示例。保存经过删减的业务案例和本地合成测试数据。日志、测试输出和仓库文件遵循凭据和敏感业务值的脱敏要求。
- `action/runtime` 负责发布计划、执行和治理，`action/http` 负责部署和传输。两者通过可选 `dy-ontop` profile 构建。发布目录和写映射参见[动态本体 v1](docs/dy-ontop/08-dynamic-ontology-v1.md)。
- 工作流通过可选 `workflows.file` 发布。新增配置兼容性以公开 Foundry SDK 的字段和状态为依据。Agent 确认必须复用已审阅版本，自动化只读取已提交的成功审计并以稳定键执行效果。 [工作流部署](docs/dy-ontop/09-configured-workflows.md)
- `dyontop` 发行包复用 Ontop 查询命令，内嵌 DuckDB 示例用于验证读映射和 SPARQL，Action CLI 使用同一发行包中的独立 PostgreSQL 服务 JAR。 [CLI 与样例](docs/dy-ontop/10-cli-and-duckdb.md)
- `studio` 桌面版从业务本体图谱进入，通过 JDBC 读连接、本体、读映射和已发布 Action 生成对象列表、详情及类型化表单。基于 JDBC 元数据生成的映射只处理已有表的读取，使用稳定主键构造对象 IRI，并与发布的对象类和 IRI 契约对齐。写入继续由 PostgreSQL Action 服务处理。复用业务工作区 ZIP 时按会话提供 JDBC 密码和 Action 令牌。内置订单、库存与自动化从导航打开，SPARQL、SQL 和配置编辑从 **配置与调试** 进入。CLI 的 `dyontop studio` 提供可选的本地 Web 开发工作台。
- Studio 草稿校验复用 Ontop 和 Action 目录解析。Action 服务按规范 IRI、身份和发布配置执行对象匹配和预检。用户确认的参数、对象与版本随写请求提交。 [Studio 使用说明](docs/dy-ontop/11-studio.md)
- 桌面标签页用工作区 ID 绑定视图和 JDBC 查询上下文。标签的移动和分屏不能切换其数据库或 Action 凭据。保存布局时复用现有工作区 ZIP 的凭据清理规则，Windows 可选卸载只清理软件管理的目录文件。标签组、拆分和拖放区域的实现遵循采用 MIT 许可的 `stablyai/orca`。
- 图谱通过 Ontop 读取类型和真实业务关系，并用发布服务检查当前对象的可执行动作。提交后分别核对字段读回、关联对象的动作状态和执行 ID。业务设计表单生成可导出的 OWL 草稿；SQL 写映射仍由 Action 服务显式发布。
- Studio 的本体图复用 Eclipse Layout Kernel 计算卡片、连线和关系标签的位置，并由 JGraphX 绘制。动作更新业务字段时复用当前布局。图结构或关系文字发生变化时重新排布。
- 桌面浅色和深色外观复用 FlatLaf，图谱和语法编辑器从同一组语义颜色取值。切换外观时保留现有视图实例、草稿、对象选择和分屏。
- 桌面 AI CLI 助手将提供者发现、进程调用和领域草稿编译分开。提供者只接收用户需求与当前任务的业务元数据。读映射由 JDBC 主键与外键信息生成。状态流转 Action 由结构化草稿生成，经现有本体和 Action 目录校验后暂存。发布与执行业务数据变更继续走已有治理入口。
- Agent Skill 只能在用户明确选择的项目目录中预览和安装。禁止修改全局 CLI 配置、个人 Skill 或其他项目。解除关联时按记录核对 Skill 内容，保留用户已修改的文件、数据库和工作区 ZIP。
- 业务 Skill 从 Action 草稿或已发布表单生成标准项目 `SKILL.md`。结构化引用包含本体、对象类、Action 和版本。再次使用时从当前项目读取实时对象、重新预检并复用常规人工确认及审计入口。Skill 只保存使用方法与 Action 引用。 [业务 Skill](docs/dy-ontop/14-agent-workspace.md#保存和复用业务-skill)
- Codex 接入调用官方本机 CLI 并沿用其认证。模型请求使用内置 OpenAI 提供者，过滤自定义模型地址和代理环境。Bot 的 Skill 与 stdio 工具使用单次会话配置，业务提交交给现有 Studio 审阅与确认。
- Agent Bot 的进程管理及 Codex JSON 事件沿用 MIT 许可的 Orca 源码。使用 `studio/src/main/agent-process-host/build-bundle.sh` 更新已固定版本的源码包。Studio 保留目录及凭据范围、公开 CLI 参数和业务审阅校验。运行时随原生软件包交付。
- AI CLI 适配器以厂商公开文档中的命令、参数、配置键和协议为准。借鉴其他项目的实现时逐项核对接口来源。CLI 缺少隔离或输出所需的公开参数时提示升级。 [适配器契约](docs/dy-ontop/13-ai-cli.md#cli-接口)
- 桌面 Agent 选择器用工作区绑定的目录启动官方交互 CLI，沿用用户安装和认证。启动只修改子进程所需的环境，避免把应用令牌传给 CLI。只有公开的结构化输出适配器可以进入 Studio 的草稿生成流程。 [交互启动](docs/dy-ontop/13-ai-cli.md#打开-agent-cli)
- CLI 和 MCP 复用 Studio 的本体、读映射和 Action 逻辑。MCP 会话绑定启动时选定的工作区，提供探索和预检。正式提交使用已有授权、已审阅版本、事务和幂等入口。
- 文件数据在用户选定的作用域中预览。结构化记录、文档段落和外部 RDF 使用可携带来源的只读快照，与现有 OBDA 映射在同一 Ontop 查询上下文中使用。模型抽取的候选结论应经业务审阅后进入正式本体。 [多源接入](docs/dy-ontop/15-mixed-sources.md)
- 常规工作区与 **问 Agent** 同时提供。Agent 助手使用用户选择的文件或目录生成导入草稿，复用 Studio 读映射、本体和 Action 预检。向外部 AI CLI 分配工作时，只发送任务所需的上下文。MCP 的导入和草稿输出须限定到显式选择的目录，源文件保留，业务提交走独立确认。
- Agent 屏幕提示绑定 Studio 注册的控件。提示文本不得触发控件动作。验收应覆盖实际锚点、步骤切换、关闭后继续操作，以及分屏或切换工作区后的提示范围。
- Agent 界面命令通过显式工具调用发起。复用 Studio 注册的菜单命令和可见业务控件，绑定当前工作区及标签页，在切换后重新发现命令。业务变更保留正常表单、预检和确认。截图由用户选择捕获业务视图并预览，用官方 CLI 附件选项发送。项目 Wiki 使用项目内 Markdown 和版本检测，链接与截图均视为上下文数据。 [操作与协议](docs/dy-ontop/14-agent-workspace.md#从-agent-调用-studio-命令)
- Studio 默认在所选项目目录内保存版本。快照复用凭据清理逻辑，恢复生成带来源的新配置草稿并保留未保存配置。Git 镜像由用户启用，使用项目内独立仓库。原生审计通过现有 Action 服务读取事务回执，继续遵循租户与调用者授权。
- Studio 预览版使用 `dyontop-studio-v<版本>-preview.<序号>` 标签发布。GitHub Actions 验证实际桌面启动、内置数据库示例、CLI 和 Action 后发布同次运行的文件及 SHA-256 校验。桌面示例使用独立本地数据库，托管驱动从固定目录下载并校验后加载。
- 分平台发布时，用仓库发布凭据将标签指向通过验收的提交。采用分批发布流程时，取消该标签产生的自动发布任务，再在 `.github/studio-preview-release.json` 指定标签和验收运行编号。发布工作流核对标签、成功的原生测试与构建产物。Windows、Linux 和 Intel Mac 从同一个 Draft Release 下载验收后一起公开，Apple 芯片包通过相同版本的原生验收后补到同一 Release，并更新校验清单。
- Studio 从官方 GitHub Releases 检查平台更新，按发布记录核对文件大小和 SHA-256。安装前沿用正常的工作区退出检查。Windows 安装版复用 MSI 升级，便携包保留升级前的应用目录。

## 测试要求

- 运行覆盖改动的 reactor 测试，例如 `./mvnw -B -pl <module> -am test`。跨查询、映射或发布边界的改动追加 RDF4J、OWLAPI、CLI/Endpoint 和 SPARQL/R2RML 合规回归，参见[测试方案](docs/dy-ontop/05-roadmap-and-testing.md)。
- 对 Action 关键路径覆盖参数和 RDF 类型、未绑定或多行结果、ASK 拒绝、SQL 行数、前置权限、幂等和审计。用真实 PostgreSQL 验证同连接、提交、回滚、并发和未知提交结果。H2 用于轻量功能验证。
- 跨 Action 运行时和 HTTP 的修改运行[动态本体验收命令](docs/dy-ontop/05-roadmap-and-testing.md#动态本体验收)。实库测试使用可以独立创建和清理 fixture 的空测试库。
- 端到端写回测试通过正常 Action 入口执行，随后通过原有 SPARQL 入口验证可见效果。保留 Action 未启用时的向后兼容检查。
- 修改 Studio 的业务工作区、表映射或 Action 表单时，运行原生桌面验收。预约 fixture 通过真实 JDBC 元数据和已发布的 Action 生成待办，再用独立连接检查业务更新与成功审计。
- 修改本体图或业务设计表单时，从原生包实际点选图节点，验证长名称、缩放和窄视口内的卡片及关系标签，检查供应商状态变更后的布局和关联订单的审批资格，并验证用表单新增的类型显示在本体模型。
- 修改标签页、分屏和工作区切换时，在原生包中用两个独立 PostgreSQL 数据库及 Action 服务验收实际鼠标拖放、跨工作区写回、凭据隔离和应用重启后布局恢复。发布视频应使用同版桌面包录制。
- 修改外观时，在原生包中验证浅色和深色、配置编辑中的选区和草稿、图谱回执和关系路线，以及重启后恢复主题和侧栏状态。
- 修改 AI CLI 助手时，用本地 JSON stdio 夹具验收原生桌面中的草稿拒绝、跨表 VKG、审阅和导出。实库断言暂存前后无业务写入，再独立部署导出的 Action，验证正常事务提交和审计。
- 修改 Agent 工作区时，覆盖项目目录隔离、已有文件保护、链接路径拒绝和解除关联。用桌面发行包中的 CLI 和 MCP 连接独立 PostgreSQL，验证图谱、草稿校验、Action 预检、幂等提交和审计。
- 修改业务 Skill 时，运行 `dyontop_desktop_booking.py --business-skill` 和 `--assistant`，检查版本匹配、草稿保存、重启后重新预检、真实提交和审计。校验标准 Skill 文件只写到所选项目，并检查业务输入和凭据的隔离。
- 修改 Codex Bot 时，从原生包运行 `dyontop_desktop_booking.py --codex-bot` 和 `dyontop_desktop_smoke.py --agent-recovery`。检查 CLI 自动检测、旧版拒绝、公开的 JSON 事件、临时 Skill、只读工具范围、实库预检、确认交接和用户配置保护。Windows 验收要覆盖 npm 安装与含双引号的配置参数。
- 修改 Agent 界面命令、项目 Wiki 或图片附件时，用原生包验证 Markdown 正反向导航、截图预览、官方 `--image` 附件、过期目录拒绝和命令交接。外部 CLI 用 `dyontop_desktop_smoke.py --agent-launcher` 检查实际终端下的工作区绑定。
- 修改 Agent 选择器时，从 Linux 原生包运行 `dyontop_desktop_smoke.py --agent-launcher`，检查真实终端、CLI 选择、指定目录与工作区默认值，以及仅在会话内提供的 `dyontop` 路径。
- 修改 Agent 导入时，从未关联的资料目录验证识别、冲突处理、凭据清理、MCP 新建输出和导入后探索。用原生界面操作同一流程，并检查从 Agent 草稿打开的常规工作区带入正确的数据源。
- 修改知识接入时，运行 `StudioKnowledgeImportTest` 和原生 `dyontop_desktop_smoke.py --knowledge`。覆盖文档定位、已存在对象复用、取消建议后不入图、SPARQL 命名图与 Neo4j Query API 的实服务读取。
- 修改版本与审计时，用原生包验证版本摘要、历史恢复、保留未保存配置，以及按执行 ID 查询 PostgreSQL 回执和对象前后版本。验证在未启用 Git 时也能使用版本记录。
- 汇报实际测试命令、结果和仍待验证的环境或行为。文档改动检查相对链接、Mermaid 图及示例的一致性。
