# Action 事务边界

采用调用方持有的 JDBC `Connection` 执行 Ontop 的 SELECT/ASK。事务协调器从 Action 写池取得一条连接，设置隔离级别、禁用 autocommit，并把同一连接用于语义读取、显式 DML 和成功审计。连接状态、写入、提交、回滚与回收都由协调器负责。普通 Ontop 查询继续走现有读入口。

## 两种方案

| 事项 | 复用现有 `OntopConnection` / `SQLConnection` | 新增同连接查询入口 |
| --- | --- | --- |
| 能直接复用的部分 | 有 `setAutoCommit`、`commit` 和 `rollBack`，还能经 `createStatement()` 执行 SPARQL。公开接口主打 OBDA 读事务，写入仍需接入底层 JDBC。 | 调用方显式传入事务连接和 `QueryReformulator`。沿用 Ontop 的查询工厂、改写、SQL 执行及 RDF 结果转换。 |
| 隐式提交 | `SQLConnection.createStatement()` 使用当前驱动配置的 initializer。PostgreSQL 在 `jdbc.fetchSize > 0` 时把 autocommit 设为 `false`，关闭语句时执行 `COMMIT`。SELECT 和 ASK 的结果集都可能触发语句关闭。沿用该路径需为 Action 增加专用的初始化与清理分支。 | JDBC 语句只设置查询超时和 fetch size，关闭时释放查询资源。写事务由协调器提交，游标关闭可在该事务内完成。 |
| 断线和资源所有权 | `SQLConnection.createStatement()` 发现连接已关会重新向 connector 借连接。要固定事务，还得给现有连接包装增加禁止重借的模式，并区分包装层与行动调用方的关闭责任。RDF4J 的 `begin()` 只更新活动标志，带隔离级别的重载为空实现。 | 查询只使用调用方连接。连接已关闭或仍开启 autocommit 时直接失败。SQL 执行失败保留 JDBC cause。所有查询同步完成，结果集与语句在返回前关闭。 |
| ASK 后的并发写入 | 即使为连接包装补齐事务所有权，`READ COMMITTED` 下 ASK 和后续 DML 仍是两条语句，需要数据库端写入保护。 | 采用相同的数据库并发保护。更换入口解决事务归属，写入条件解决 ASK 与 DML 之间的竞争。 |
| 变更范围 | 需要改动连接包装、驱动终结器的选择与后续 JDBC 写入访问方式，并重新检查现有查询入口。 | 增加一个 Guice 组件和测试，沿用现有连接包装、驱动终结器及公开查询接口。 |

相关源码见 [OBDAConnection 的读事务方法](../../engine/system/core/src/main/java/it/unibz/inf/ontop/answering/connection/OBDAConnection.java#L34)、[SQLConnection 的重借逻辑](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/SQLConnection.java#L66)、[PostgreSQL 初始化与关闭](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/PostgresJDBCStatementInitializer.java#L18)、[RDF4J begin 实现](../../binding/rdf4j/src/main/java/it/unibz/inf/ontop/rdf4j/repository/impl/OntopRepositoryConnectionImpl.java#L558)和 [SQLQuestStatement 的结果集关闭回调](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/SQLQuestStatement.java#L164)。

## 外部实现对照

| 公开实现 | 可核对的行为 | 对 Dynamic Ontop 的取舍 |
| --- | --- | --- |
| Palantir OSDK TypeScript | `applyAction` 通过同一个接口选择 `VALIDATE_ONLY` 或 `VALIDATE_AND_EXECUTE`，后者仍处理返回的校验失败。单项执行传递 `transactionId`。 | 区分调用方的提前校验与执行中的校验。真正写入时重新评估权限和条件。 [applyAction](https://github.com/palantir/osdk-ts/blob/555023ea459b87fd4550fd858d727a06cd2ffac0/packages/client/src/actions/applyAction.ts#L171) |
| Palantir Foundry Platform Python SDK | Action apply 与 Query execute 都可接受同一个实验性的 Ontology `transactionId`。事务客户端还提供按顺序提交编辑请求的 `post_edits`。公开代码描述的是 API 事务上下文，服务端的锁与隔离实现没有在这些 SDK 中公开。 | 同一执行上下文同时覆盖读取与写入。Dynamic Ontop 的本地 PostgreSQL 边界用调用方持有的 JDBC 连接来表达。 [Action client](https://github.com/palantir/foundry-platform-python/blob/00689d4ef4b067438694b2f273ed33927012b357/foundry_sdk/v2/ontologies/action.py#L59) · [Query client](https://github.com/palantir/foundry-platform-python/blob/00689d4ef4b067438694b2f273ed33927012b357/foundry_sdk/v2/ontologies/query.py#L59) · [OntologyTransaction client](https://github.com/palantir/foundry-platform-python/blob/00689d4ef4b067438694b2f273ed33927012b357/foundry_sdk/v2/ontologies/ontology_transaction.py#L59) |
| Spring JDBC | `DataSourceUtils` 优先取事务绑定的连接，`DataSourceTransactionManager` 负责物理 commit、rollback 和清理。 | 借鉴连接所有权划分。本次直接传入 JDBC 连接，调用链不需要线程局部变量或 Spring 依赖。 [DataSourceUtils](https://github.com/spring-projects/spring-framework/blob/main/spring-jdbc/src/main/java/org/springframework/jdbc/datasource/DataSourceUtils.java#L91) · [DataSourceTransactionManager](https://github.com/spring-projects/spring-framework/blob/main/spring-jdbc/src/main/java/org/springframework/jdbc/datasource/DataSourceTransactionManager.java#L324) |
| Apache Jena 与 Eclipse RDF4J | Jena `Txn` 只在自己开启事务时负责正常提交和结束。RDF4J 的 Sail ASK 在所属 `SailConnection` 上求值，并在返回前关闭迭代器。 | 保持连接所有权与查询结果所有权独立。SELECT 和 ASK 在返回后只留下内存结果。 [Jena Txn](https://github.com/apache/jena/blob/main/jena-arq/src/main/java/org/apache/jena/system/Txn.java#L75) · [RDF4J SailBooleanQuery](https://github.com/eclipse-rdf4j/rdf4j/blob/main/core/repository/sail/src/main/java/org/eclipse/rdf4j/repository/sail/SailBooleanQuery.java#L45) |
| PostgREST 与 PostgreSQL JDBC | PostgREST 把 pre-request 检查与实际操作放入同一 PostgreSQL 事务，默认隔离级别为 `READ COMMITTED`。pgJDBC 根据 fetch size、结果集模式与事务状态启用向前游标。 | 读取和 DML 共享事务。连接已禁用 autocommit 时可以保留正 fetch size，由调用方决定何时结束事务。 [PostgREST Query.hs](https://github.com/PostgREST/postgrest/blob/v12.2.12/src/PostgREST/Query.hs#L75) · [pgJDBC PgStatement](https://github.com/pgjdbc/pgjdbc/blob/e1119fd5455ee0c59686f9a88afcfdbb43990fb8/pgjdbc/src/main/java/org/postgresql/jdbc/PgStatement.java) |

## ASK 后的并发修改

`READ COMMITTED` 为每条查询建立一个快照。即使 SELECT、ASK 和 DML 使用同一物理连接，其他事务也可以在 ASK 返回后提交。把 ASK 视为语义校验，最后由带保护条件的写语句裁决。PostgreSQL 在发现目标行已被并发更新时，会对该行的新版本重新检查 `WHERE`。 [PostgreSQL 事务隔离说明](https://www.postgresql.org/docs/14/transaction-iso.html#XACT-READ-COMMITTED)

以订单审批为例，SELECT 读取租户内的订单键和行版本，ASK 检查业务状态。UPDATE 使用同一租户、订单键、行版本及 `status = 'PENDING'`，并增加行版本。命中一行才继续写成功审计。命中零行返回 `WRITE_CONFLICT` 并回滚 Action。ASK 为假时在 DML 前返回 `PRECONDITION_FAILED`。所有写入途径应维护版本，删除后可重用的业务键还需要不可复用的记录代号或不会复位的版本。 [订单示例](03-action-model-and-mapping.md#订单审批示例)

跨对象和聚合规则需要明确的数据库约束，或在设计中定义加锁范围与顺序。行锁要覆盖实际参与条件的记录，并在确认条件前取得。涉及不存在的记录、范围或多对象写偏差时，评估唯一约束或 `SERIALIZABLE`。若采用可序列化隔离，冲突后的重试必须从完整 Action 开始，并重新绑定参数、检查权限与规则。只有能证明原事务未提交时才进入重试策略。 [执行流程与治理](04-execution-and-governance.md#并发与业务规则)

## 断线、回滚和提交确认

- 提交前出现连接错误时，停止本次执行。连接仍可用时回滚，故障连接由写池淘汰。新的主库连接只用于结果核对或受理另一个事务，原事务的派生参数和 ASK 结果不能沿用。
- 调用 COMMIT 后无法取得确认时，返回 `OUTCOME_UNKNOWN`。由调用方在具有同一持久化状态的主库上用原键重试，协调器通过幂等唯一约束和同事务成功收据核对结果。
- 连接持有者在已确认 commit 或 rollback 后才能恢复 autocommit 并归还连接。结果集和 statement 的关闭属于查询生命周期，连接回收属于事务生命周期。 [幂等、失败处理与历史](04-execution-and-governance.md#幂等失败处理与历史)

## 已实施的最小入口

`ontop-system-sql-core` 的 `TransactionalQueryExecutor` 提供同步的 `executeSelect` 与 `executeAsk`。给 SELECT 指定结果上限 2，Action 可以区分零行、唯一行和多行。接口接收已构造的查询和 `QueryContext`。实现通过 `QueryReformulator` 生成可执行 IQ，用 `SQLQuestStatement` 复用 RDF 项重建，同一 JDBC 连接上创建并关闭语句。ASK 的查询异常保留原有错误消息与 JDBC cause，供上层按 SQLState 分类。 [TransactionalQueryExecutor](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/TransactionalQueryExecutor.java) · [Guice 绑定](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/injection/impl/OntopSystemSQLModule.java) · [ASK SQL 异常](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/SQLQuestStatement.java#L164)

SQL 核心模块的 4 项集成测试在 PostgreSQL 14.25 上通过。测试检验正 fetch size 下 SELECT/ASK 可见本事务未提交的数据，外部连接要等调用方提交才看得到更新。测试也覆盖回滚、ASK 后的并发更新、实际后端断线以及拒绝 autocommit 和已关闭的连接。订单审批使用该入口编排事务内的 SELECT、ASK、UPDATE 和成功审计。 [查询入口的 PostgreSQL 测试](../../engine/system/sql/core/src/test/java/it/unibz/inf/ontop/answering/connection/TransactionalQueryPostgreSQLTest.java) · [订单审批](07-order-approval.md)

在可创建和清理测试表的 PostgreSQL 14 实例上运行。提供 JDBC URL 时，Maven 启用 `postgresql-transaction-tests` profile，默认用户名为 `postgres`。将环境变量 `PG_TEST_PASSWORD` 设为该隔离测试库的密码。

```sh
./mvnw -B -pl engine/system/sql/core -am \
  -Dtest=TransactionalQueryPostgreSQLTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dontop.test.postgresql.url=jdbc:postgresql://127.0.0.1:7777/postgres \
  -Dontop.test.postgresql.password="$PG_TEST_PASSWORD" test
```
