# Dy-Ontop 仓库开发指南

## 项目目标

Dy-Ontop 基于 Ontop 的虚拟知识图谱与 OBDA 查询能力，引入可建模、可授权、可审计的业务 Action。Action 以业务本体中的目标类为语义锚点，用 SPARQL SELECT 绑定必要参数、用 ASK 判断前置条件，并执行显式映射中已审核的参数化 SQL。

[设计目录](docs/dy-ontop/README.md)记录源码基线、模块边界、Action 模型、事务和测试方案。后续改动涉及本体、映射、连接或公开接口时，先核对相关源码和设计。设计提案在架构评审后进入实现。

## 架构原则

- 保留现有 SPARQL、RDF4J、OWLAPI、CLI 和读映射格式的兼容性。通过显式启用的 Action API 暴露写入能力，保持依赖由 Action 指向 Ontop 查询模块。
- 复用 Ontop 的 RDF 项、查询工厂、改写与结果转换。业务写入集中在已发布的 Action 映射，使用类型化 JDBC 参数。动态输入只能进入值槽。
- 一个请求固定发布版本、身份上下文、目标和数据源。由事务协调器持有同一个 JDBC 连接，管理提交、回滚与资源回收。Action 查询语句的关闭只能释放查询资源。目标身份、并发版本和关键业务条件以 DML 谓词、数据库约束或适当的锁保护。
- 默认拒绝写入权限。认证、对象授权和审计需要覆盖正常入口。成功审计与业务写入同事务，未知提交结果通过持久记录核对。日志与历史按作用域和字段最小化。

## 开发规范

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
- Studio 预览版使用 `dyontop-studio-v<版本>-preview.<序号>` 标签发布。GitHub Actions 验证实际桌面启动、内置数据库示例、CLI 和 Action 后发布同次运行的文件及 SHA-256 校验。桌面示例使用独立本地数据库，托管驱动从固定目录下载并校验后加载。
- 分平台发布时，通过 `.github/studio-preview-release.json` 指定既有标签和验收运行。先发布已通过验收的平台，Apple 芯片包通过相同标签的原生验收后补到同一 Release，并更新校验清单。

## 测试要求

- 运行覆盖改动的 reactor 测试，例如 `./mvnw -B -pl <module> -am test`。跨查询、映射或发布边界的改动追加 RDF4J、OWLAPI、CLI/Endpoint 和 SPARQL/R2RML 合规回归，参见[测试方案](docs/dy-ontop/05-roadmap-and-testing.md)。
- 对 Action 关键路径覆盖参数和 RDF 类型、未绑定或多行结果、ASK 拒绝、SQL 行数、前置权限、幂等和审计。用真实 PostgreSQL 验证同连接、提交、回滚、并发和未知提交结果。H2 用于轻量功能验证。
- 跨 Action 运行时和 HTTP 的修改运行[动态本体验收命令](docs/dy-ontop/05-roadmap-and-testing.md#动态本体验收)。实库测试使用可以独立创建和清理 fixture 的空测试库。
- 端到端写回测试通过正常 Action 入口执行，随后通过原有 SPARQL 入口验证可见效果。保留 Action 未启用时的向后兼容检查。
- 修改 Studio 的业务工作区、表映射或 Action 表单时，运行原生桌面验收。预约 fixture 通过真实 JDBC 元数据和已发布的 Action 生成待办，再用独立连接检查业务更新与成功审计。
- 修改本体图或业务设计表单时，从原生包实际点选图节点，验证长名称、缩放和窄视口内的卡片及关系标签，检查供应商状态变更后的布局和关联订单的审批资格，并验证用表单新增的类型显示在本体模型。
- 修改标签页、分屏和工作区切换时，在原生包中用两个独立 PostgreSQL 数据库及 Action 服务验收实际鼠标拖放、跨工作区写回、凭据隔离和应用重启后布局恢复。发布视频应使用同版桌面包录制。
- 修改外观时，在原生包中验证浅色和深色、配置编辑中的选区和草稿、图谱回执和关系路线，以及重启后恢复主题和侧栏状态。
- 汇报实际测试命令、结果和仍待验证的环境或行为。文档改动检查相对链接、Mermaid 图及示例的一致性。
