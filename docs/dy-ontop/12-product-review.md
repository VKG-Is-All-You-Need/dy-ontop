# 产品对比与实库验证

用订单审批检查从打开配置到验证写回的完整路径。Dy-Ontop 的工作区由本体、读写映射和工作流文件组成。Ontop 将 SPARQL 改写为数据库查询，Action 服务在 PostgreSQL 事务内解析目标、检查前置条件并提交写回和成功审计。 [Studio 操作流程](11-studio.md) · [事务设计](06-action-transaction-boundary.md)

## 同类工具对比

| 工具 | 公开实现中的做法 | Dy-Ontop 的进展 |
| --- | --- | --- |
| Palantir Foundry | Action Type API 提供动作目录与参数类型，OSDK 通过模式区分预检和执行。Object Sentinel 用对象变更触发预设操作。 | Studio 用权限过滤后的已发布目录生成表单。确认阶段固定参数和行版本，PostgreSQL 保存回执。现有 YAML 自动化可以监听已提交的创建事件并执行审批。 [Action Type SDK](https://github.com/palantir/foundry-platform-python/blob/00689d4ef4b067438694b2f273ed33927012b357/foundry_sdk/v2/ontologies/action_type.py#L238-L287) · [OSDK applyAction](https://github.com/palantir/osdk-ts/blob/555023ea459b87fd4550fd858d727a06cd2ffac0/packages/client/src/actions/applyAction.ts#L182-L212) · [Object Sentinel](https://github.com/palantir/osdk-ts/blob/555023ea459b87fd4550fd858d727a06cd2ffac0/packages/client.unstable/src/generated/object-sentinel/api/__components.ts) |
| Hasura | Console 把动作定义、入参和实时调用测试放在同一工作台。 | Studio 可编辑 Action 定义和写映射，验证草稿，然后调用已发布的 Action。发布目录里的参数类型为表单和其他客户端提供相同契约。 [Hasura 快速入门](https://github.com/hasura/graphql-engine/blob/0c023c9a3418f9d05f53b09fb84d2c09218368ef/docs/docs/actions/quickstart.mdx#L139-L151) |
| DBeaver | 提供 SQL 编辑器、执行计划与数据库驱动管理。 | **查看 SQL** 展示 Ontop 生成的 SQL 与 RDF 构造步骤，执行控制台按阶段显示耗时。数据库自己的物理执行计划仍由相应数据库工具提供。 [DBeaver README](https://github.com/dbeaver/dbeaver/blob/44090eae32187167acf7898cdc92cf7c5c7e8e77/README.md#L10-L15) |
| Supabase CLI | 用 `init` 和 `start` 启动可重复的本地环境。 | `dyontop studio` 直接运行内置 DuckDB 样例。工作区可通过 ZIP 恢复并复用配置。PostgreSQL 写回样例目前按部署指南初始化。 [Supabase 本地开发](https://github.com/supabase/cli/blob/6666a6af5b243e968de4ff42a98dfe8133925682/README.md#L51-L74) · [Dy-Ontop CLI](10-cli-and-duckdb.md) |

## 内核测量

在同一台机器上使用 JDK 11、PostgreSQL 14 和同版本 JDBC 驱动，对比 Studio Preview 1 的事务查询入口和改动后的入口。向测试表写入 25 万条记录，每条包含一个 128 字节的文本值。SPARQL SELECT 投影该值，事务入口取前两条来判断绑定是否唯一。每种设置预热五次并采样十五次，计时涵盖 Ontop 改写、JDBC 执行和 RDF 结果转换。

| JDBC fetch size | Preview 1 中位数 | 改动后中位数 |
| --- | ---: | ---: |
| 500（默认） | 1.92 ms | 1.00 ms |
| 0 | 202.35 ms | 0.96 ms |

事务 SELECT 在 JDBC 执行前设置最大行数，也把正数 fetch size 限制在调用方需要的范围内。零行、唯一行和多行绑定的判断保持原有语义。上表衡量的是该查询入口在合成输入上的耗时。真实审批还包含授权、ASK、版本校验、DML、审计和提交。 [查询入口](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/TransactionalQueryExecutor.java) · [PostgreSQL 回归测试](../../engine/system/sql/core/src/test/java/it/unibz/inf/ontop/answering/connection/TransactionalQueryPostgreSQLTest.java)

在部署检查中，Dy-Ontop 会把写映射解析出的插入列、赋值列、条件列和递增表达式引用与 PostgreSQL 元数据核对。测试将订单状态列改成一个不存在的名字，确认部署检查直接报告具体列。 [实库测试](../../action/runtime/src/test/java/it/unibz/inf/ontop/action/DynamicActionPostgreSQLTest.java)

## 验收记录

- JDK 11 下运行 Action、连接、HTTP 和配置测试，其中 25 项连接真实 PostgreSQL。覆盖版本冲突、失败回滚、同键重放、权限隔离和已提交事件的自动化。
- 用发行 ZIP 跑通 DuckDB SELECT、ASK、SQL 改写预览和工作区导出再打开。写回从同一发行包启动 PostgreSQL Action 服务。在桌面和手机宽度检查界面，验证 JSON 中的 `9007199254740993` 命中正确订单，并在丢失提交回执后用原键重试。SPARQL 最终读到 `APPROVED` 与版本 `9`，数据库仅记录一次成功审计。

## 后续优先项

1. 给 PostgreSQL 样例补充可重复启动入口，让 DuckDB 查询体验自然过渡到同库写回。
2. 让工作区记录文件角色与原始路径，并在导出时核对服务配置引用，减少自定义项目迁移成本。
3. 增加持续运行的自动化负载测试。当前登记逻辑每轮查询从规则首次启用时间开始筛选未处理事件。历史规模增长后，优先评估与成功审计同事务的持久队列，测试迟提交事件和升级补录。 [自动化登记实现](../../action/runtime/src/main/java/it/unibz/inf/ontop/action/WorkflowStore.java)
