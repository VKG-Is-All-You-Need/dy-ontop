# 执行流程与治理

Java `ActionService` 和 HTTP 应用使用同一个运行时。动作目录固定每个版本的定义、目标、权限、SELECT、ASK 和写入步骤。事务协调器使用 `READ COMMITTED`，持有同一条 PostgreSQL 主库连接，直到业务变更、幂等登记和成功审计提交或回滚。 [运行时](../../action/runtime/src/main/java/it/unibz/inf/ontop/action/ActionService.java) · [事务协调器](../../action/runtime/src/main/java/it/unibz/inf/ontop/action/ActionTransaction.java)

## 一次 Action 调用

```mermaid
flowchart TD
    start["认证 · 动作授权 · 输入与创建目标校验"]
    txn["开启 PostgreSQL 主库 JDBC 事务"]
    claim{"用唯一键登记本次执行"}
    stored{"已提交收据的摘要一致？"}
    resolve["已有目标执行 SELECT 绑定"]
    check["按顺序执行 ASK"]
    dml["执行带租户、目标和版本条件的 DML<br/>校验每步影响行数"]
    audit["同一事务写成功审计及收据"]
    commit{"取得 COMMIT 确认？"}
    success["返回成功收据"]
    rollback["回滚事务"]
    attempt["尽力独立登记拒绝或失败"]
    fail["返回稳定错误码"]
    unknown["OUTCOME_UNKNOWN<br/>调用方用原幂等键重试"]

    start -->|通过| txn --> claim
    start -->|拒绝执行| attempt
    claim -->|已有登记| stored
    claim -->|已有目标的新登记| resolve --> check
    claim -->|创建目标的新登记| check
    stored -->|一致| commit
    stored -->|冲突| rollback
    check -->|通过| dml --> audit --> commit
    check -->|拒绝或失败| rollback
    resolve -->|绑定失败| rollback
    dml -->|写入或行数异常| rollback
    audit -->|审计失败| rollback
    rollback --> attempt --> fail
    commit -->|已确认| success
    commit -->|结果未知| unknown
    unknown -.->|新请求| start
```

1. 认证入口建立可信的主体、租户和角色。运行时按 IRI 和准确版本选计划，检查角色和输入参数。创建动作在借连接前核对由租户及键生成的目标 IRI。
2. 事务协调器取一条干净的写连接，设置 `autoCommit=false`，登记 `(tenant_id, actor_id, action_iri, idempotency_key)`。同键并发请求在 PostgreSQL 唯一约束处等待。已有的登记进入回放检查。
3. 已有目标用可信租户和目标 IRI 调用 `TransactionalQueryExecutor`。SELECT 的结果必须恰好一行，且所有必填派生值符合 RDF 类型和约束。使用同一连接顺序执行 ASK。每条查询在返回前关闭结果和语句。
4. 各步以 `PreparedStatement` 绑定规范化后的 JDBC 值，并检查受影响行数。主步骤明确比较目标键、租户和从 SELECT 取得的版本，或由唯一约束裁决创建竞争。返回零行的受保护更新或删除按 `WRITE_CONFLICT` 回滚。
5. 写入成功收据后提交。审计插入故障触发业务回滚。正常结束后才能恢复 autocommit 和归还连接。连接失效时终止本次调用，由事务协调器回收故障连接。

## 并发与业务规则

`READ COMMITTED` 对每条语句取得快照。即使使用同一物理连接，SELECT 或 ASK 结果也可能在 DML 前过时。发布前应为影响提交的每个可变条件安排 WHERE 条件、数据库约束或覆盖相应对象的加锁策略，并用 PostgreSQL 验证。

- 主 UPDATE／DELETE 绑定可信租户、目标键和行版本。主 UPDATE 同时增加版本。业务状态通过谓词重新核验，例如审批 UPDATE 的 `status = 'PENDING'`。同一业务行的所有写入途径都需维护版本。订单样例由数据库保留已分配的订单键并约束版本前进，使删除前的旧绑定无法命中后续订单。 [订单 schema](../../action/examples/orders/orders.sql)
- 创建依赖唯一性、检查及引用约束。主写步骤先获得目标行上的写锁，附加步骤限定于相同租户和目标键的关联关系，每步都受影响行数约束。带触发器或级联的计划要审核完整效果。
- v1 的对象授权以可信租户为范围，并结合动作角色和可配置的 ASK。用于提交裁决的授权属性和业务条件须受数据库保护。依赖多个可变对象或聚合结果的规则需要独立设计并验证锁、约束或隔离级别。

## 幂等、失败处理与历史

幂等键按租户、主体、Action IRI 隔离。服务用 HMAC-SHA-256 对版本、目标 IRI 和规范化输入计算摘要。同键、同摘要且通过当前动作授权的请求返回原成功收据。摘要不同返回 `IDEMPOTENCY_CONFLICT`。回放使用已经提交的收据，即使目标随后已更新或删除。

- 业务事务回滚时，登记和成功审计也回滚。已授权的调用方可以用原键再次提交，重新绑定参数并检查条件。部署时按幂等窗口保留相关 Action 版本、执行记录、收据及 HMAC 密钥。
- 已调用 `commit()` 但丢失应答时，HTTP 返回 `202 OUTCOME_UNKNOWN`，提示调用方使用原键及原载荷重试。主库保留同一持久化状态时，同键的新事务会等待原事务完成，读取已提交收据，或在原事务回滚后取得执行资格。遇到故障转移时，能否安全重试取决于新主库是否保留原主库的已提交状态。v1 的核对入口是同键重试。
- 主事务退出后，运行时尽力用独立连接写入 `REJECTED`、`FAILED` 或 `OUTCOME_UNKNOWN` 尝试事件。成功收据总是和业务写入原子提交，尝试事件的持久化依赖审计库可用性。`OUTCOME_UNKNOWN` 是一次尝试的观测状态，后续同键取得的成功收据代表提交结果。
- `action_history` 授权查询自己的执行和尝试，`action_auditor` 授权查询同租户历史。HTTP 提供按执行 ID 查看及按时间降序分页，范围由认证主体决定。历史仅保留动作、版本、目标、时间、主体、结果版本、影响行数和稳定错误码等字段。 [历史存储](../../action/runtime/src/main/java/it/unibz/inf/ontop/action/ActionExecutionStore.java)

## HTTP 与部署权限

HTTP 用服务端配置的 Bearer 摘要查找可信租户、主体和角色。数据库服务角色只应获得读映射、计划写表及登记／审计表所需权限。迁移和映射发布使用独立授权。HTTP 应用默认关闭 Ontop 查询日志和可能包含展开值的诊断输出。审计表存储输入摘要，业务原值只经 JDBC 槽进入映射指定的列。 [安装与启动](08-dynamic-ontology-v1.md#安装与启动)

| 情况 | 领域语义 | HTTP |
| --- | --- | --- |
| 成功或重放已有收据 | `SUCCEEDED` | `200` |
| 提交结果待确认 | `OUTCOME_UNKNOWN` | `202` |
| 身份无效或权限不足 | `UNAUTHENTICATED`／`FORBIDDEN` | `401`／`403` |
| 动作、目标或执行记录不可用 | `ACTION_UNAVAILABLE`／`TARGET_UNAVAILABLE`／`EXECUTION_UNAVAILABLE` | `404` |
| 请求结构、绑定输入无效 | `INVALID_INPUT` | `400` |
| ASK 为假、写入或幂等冲突 | `PRECONDITION_FAILED`／`WRITE_CONFLICT`／`IDEMPOTENCY_CONFLICT` | `409` |
| 绑定结果歧义、查询、SQL 或审计执行异常 | `BINDING_ERROR`／`EXECUTION_FAILED` | `500` |
