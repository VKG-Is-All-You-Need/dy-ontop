# Dynamic Ontop 技术设计

本文档以本仓库 `version5` 的 `efeac43a26e834727a23d771a77f304c5a8d08db` 为源码基线，Maven 项目版本为 `5.6.0-SNAPSHOT`。动态本体 v1 随可选 `dy-ontop` profile 构建，支持发布自定义 Action、事务内读取与写回、授权、幂等重试和历史查询。 [源码基线](https://github.com/VKG-Is-All-You-Need/dy-ontop/tree/efeac43a26e834727a23d771a77f304c5a8d08db) · [部署和 API](08-dynamic-ontology-v1.md)

Dynamic Ontop 保留 Ontop 的 OBDA 查询能力。参考 Palantir Foundry Ontology 将业务动作纳入对象模型的思路，每个 Action 都有可引用的标识、版本、目标类、参数契约、前置条件和访问策略。应用可以先用 SPARQL 发现业务对象，再按标识和版本调用已发布的 Action，并查询本次执行的历史。

| 文档 | 内容 |
| --- | --- |
| [Ontop 源码分析](01-ontop-source-analysis.md) | Maven reactor、模块依赖、查询入口与改写、映射、连接生命周期、扩展点 |
| [整体技术架构](02-architecture.md) | Mermaid 架构图、模块职责、现有接口复用、改动边界、配置与兼容性 |
| [Action 模型与映射语言](03-action-model-and-mapping.md) | RDF 形式化表示、参数与目标约束、SPARQL 绑定和 ASK、版本化 YAML 映射及订单示例 |
| [执行流程与治理](04-execution-and-governance.md) | Mermaid 执行流程、JDBC 事务、并发约束、幂等、错误语义、权限、审计和历史 |
| [实施与测试](05-roadmap-and-testing.md) | 分阶段交付、验收测试、兼容性检查、待评审决策 |
| [Action 事务边界](06-action-transaction-boundary.md) | 两个连接方案、开源实现对照、并发保护和已实现的最小入口 |
| [订单审批最小闭环](07-order-approval.md) | 实际 Java 入口、数据库迁移、事务与幂等契约、实库复现 |
| [动态本体 v1](08-dynamic-ontology-v1.md) | Maven 构建、数据库安装与升级、配置发布、HTTP 与 Java 接入、订单示例 |
| [可配置的 Agent 和自动化](09-configured-workflows.md) | 外部 YAML、Foundry v2 Action 接口、Agent 审阅和 PostgreSQL 自动化部署 |
| [Dynamic Ontop CLI 与 DuckDB 示例](10-cli-and-duckdb.md) | 发行包、内嵌 DuckDB 订单示例、SPARQL 启动参数和 Action 配置覆盖 |
| [Dynamic Ontop Studio](11-studio.md) | 从编辑本体、映射与工作流到现场校验、SPARQL 和 Action 回执 |
| [产品对比与实库验证](12-product-review.md) | Foundry 与开源工具对比、Studio 使用路径、PostgreSQL 测量和后续优先项 |
| [AI CLI 辅助建模](13-ai-cli.md) | 原生助手、多提供者接入、VKG 创建和 Action 草稿 |
| [项目 Skill、CLI 与 MCP](14-agent-workspace.md) | 项目内接入和解除、图谱探索、业务草稿、Action 预检与回执 |
| [多源接入与外部图谱](15-mixed-sources.md) | JSON、CSV、文本和 RDF 的接入，来源追踪、Ontop 事实快照与版本 |
| [Dynamic Ontop Studio 桌面版](16-orca-desktop.md) | 隔离的桌面壳、项目工作区、`dyontop.json` 配置与构建方式 |
