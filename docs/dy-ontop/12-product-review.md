# 产品对比与实库验证

用订单审批检查从打开配置到验证写回的完整路径。Dynamic Ontop 的工作区由本体、读写映射和工作流文件组成。Ontop 将 SPARQL 改写为数据库查询，Action 服务在 PostgreSQL 事务内解析目标、检查前置条件并提交写回和成功审计。 [Studio 操作流程](11-studio.md) · [事务设计](06-action-transaction-boundary.md)

## Foundry OSDK 参考

Palantir 的公开 React OSDK 文档以员工对象和新的职称为例，展示从业务对象调用类型化 Action 的方式。`validateAction` 可以单独校验参数和提交条件，`applyAction` 执行写入。SDK 提供结构化的校验原因、提交中的状态和对象编辑摘要，并刷新缓存中受影响的对象。公开的待办应用源码演示了如何在当前项目中填写并提交新任务。 [React Action 指南](https://github.com/palantir/osdk-ts/blob/main/docs/content/react/actions.mdx) · [待办应用示例](https://github.com/palantir/osdk-ts/blob/main/examples/example-tutorial-todo-app-sdk-2.x/src/CreateTaskDialog.tsx)

Dynamic Ontop 将这些产品思路用于订单审批。桌面工作区从待审批对象入手，用户查看针对该对象的检查结果，按已发布的参数核对并提交，随后查看带执行 ID 的回执。配置与查询放在单独打开的高级工作台。Action 服务在提交时重新检查授权、前置条件和行版本。 [Studio 操作流程](11-studio.md) · [事务设计](06-action-transaction-boundary.md)

## 桌面预览版验收

用当前平台的桌面发行包启动 Studio。选择订单，查看业务对象和检查结果，确认审批，核对回执中的执行 ID 和订单状态。再打开高级工作台，检查 SPARQL、SQL 和配置工具也可从桌面访问。需要验证提交后的库内状态时，可通过同库读映射查询订单，核对状态、行版本和对应的成功审计。

## 内核测量

在同一台机器上使用 JDK 11、PostgreSQL 14 和同版本 JDBC 驱动，对比 Studio Preview 1 的事务查询入口和改动后的入口。向测试表写入 25 万条记录，每条包含一个 128 字节的文本值。SPARQL SELECT 投影该值，事务入口取前两条来判断绑定是否唯一。每种设置预热五次并采样十五次，计时涵盖 Ontop 改写、JDBC 执行和 RDF 结果转换。

| JDBC fetch size | Preview 1 中位数 | 改动后中位数 |
| --- | ---: | ---: |
| 500（默认） | 1.92 ms | 1.00 ms |
| 0 | 202.35 ms | 0.96 ms |

事务 SELECT 在 JDBC 执行前设置最大行数，也把正数 fetch size 限制在调用方需要的范围内。零行、唯一行和多行绑定的判断保持原有语义。上表衡量的是该查询入口在合成输入上的耗时。真实审批还包含授权、ASK、版本校验、DML、审计和提交。 [查询入口](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/TransactionalQueryExecutor.java) · [PostgreSQL 回归测试](../../engine/system/sql/core/src/test/java/it/unibz/inf/ontop/answering/connection/TransactionalQueryPostgreSQLTest.java)

在部署检查中，Dynamic Ontop 会把写映射解析出的插入列、赋值列、条件列和递增表达式引用与 PostgreSQL 元数据核对。测试将订单状态列改成一个不存在的名字，确认部署检查直接报告具体列。 [实库测试](../../action/runtime/src/test/java/it/unibz/inf/ontop/action/DynamicActionPostgreSQLTest.java)

## 较早的验收记录

- JDK 11 下运行 Action、连接、HTTP 和配置测试，其中 25 项连接真实 PostgreSQL。覆盖版本冲突、失败回滚、同键重放、权限隔离和已提交事件的自动化。
- 用发行 ZIP 跑通 DuckDB SELECT、ASK、SQL 改写预览和工作区导出再打开。写回从同一发行包启动 PostgreSQL Action 服务。在桌面和手机宽度检查界面，验证 JSON 中的 `9007199254740993` 命中正确订单，并在丢失提交回执后用原键重试。SPARQL 最终读到 `APPROVED` 与版本 `9`，数据库仅记录一次成功审计。

## 后续优先项

1. 让工作区记录文件角色与原始路径，并在导出时核对服务配置引用，减少自定义项目迁移成本。
2. 增加持续运行的自动化负载测试。当前登记逻辑每轮查询从规则首次启用时间开始筛选未处理事件。历史规模增长后，优先评估与成功审计同事务的持久队列，测试迟提交事件和升级补录。 [自动化登记实现](../../action/runtime/src/main/java/it/unibz/inf/ontop/action/WorkflowStore.java)
