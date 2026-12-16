# Dy-Ontop 技术设计

本文档以本仓库 `version5` 的 `efeac43a26e834727a23d771a77f304c5a8d08db` 为源码基线，Maven 项目版本为 `5.6.0-SNAPSHOT`。已实现同连接 SELECT/ASK 入口，以及订单审批的事务写回、成功审计和幂等重试。 [源码基线](https://github.com/VKG-Is-All-You-Need/dy-ontop/tree/efeac43a26e834727a23d771a77f304c5a8d08db) · [根 POM](../../pom.xml) · [订单审批](07-order-approval.md)

Dy-Ontop 保留 Ontop 的 OBDA 查询能力。参考 Palantir Foundry Ontology 将业务动作纳入对象模型的思路，每个 Action 都有可引用的标识、版本、目标类、参数契约、前置条件和访问策略。应用可以先用 SPARQL 发现业务对象，再按标识和版本调用已发布的 Action，并查询本次执行的历史。

| 文档 | 内容 |
| --- | --- |
| [Ontop 源码分析](01-ontop-source-analysis.md) | Maven reactor、模块依赖、查询入口与改写、映射、连接生命周期、扩展点 |
| [整体技术架构](02-architecture.md) | Mermaid 架构图、模块职责、现有接口复用、改动边界、配置与兼容性 |
| [Action 模型与映射语言](03-action-model-and-mapping.md) | RDF 形式化表示、参数与目标约束、SPARQL 绑定和 ASK、版本化 YAML 映射及订单示例 |
| [执行流程与治理](04-execution-and-governance.md) | Mermaid 执行流程、JDBC 事务、并发约束、幂等、错误语义、权限、审计和历史 |
| [实施与测试](05-roadmap-and-testing.md) | 分阶段交付、验收测试、兼容性检查、待评审决策 |
| [Action 事务边界](06-action-transaction-boundary.md) | 两个连接方案、开源实现对照、并发保护和已实现的最小入口 |
| [订单审批最小闭环](07-order-approval.md) | 实际 Java 入口、数据库迁移、事务与幂等契约、实库复现 |

## 建议优先确认的设计

1. Action 由独立的 RDF 定义和显式 SQL 映射共同发布。调用者提交动作标识、版本、目标 IRI 和类型化参数。应用仅执行发布时已审核的 `INSERT`、`UPDATE`、`DELETE` 模板。
2. SELECT、ASK、业务 DML 和成功审计使用同一个 PostgreSQL 主库事务。保留 Ontop 的查询改写和 RDF 结果转换，在 SQL 系统模块增加一个接受调用方 JDBC 连接的查询执行入口。
3. 首个闭环用订单审批验证目标绑定、租户隔离、并发版本保护和审计原子性。通过 PostgreSQL 集成测试后再拓展到创建、删除和多步写入。
