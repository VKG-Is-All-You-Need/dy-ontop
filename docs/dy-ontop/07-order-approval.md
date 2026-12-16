# 订单审批最小闭环

`dy-ontop-action-runtime` 保留 Java 入口 `OrderApprovalAction.approve`，由根 POM 的可选 `dy-ontop` profile 纳入构建。它通过通用 `ActionService` 执行 `https://example.org/orders/approveOrder` 版本 `1.0.0`。该版本的 ASK 由 Turtle 定义，SELECT 和 UPDATE 由 YAML 定义。 [Java 入口](../../action/runtime/src/main/java/it/unibz/inf/ontop/action/OrderApprovalAction.java) · [Action 定义](../../action/runtime/src/main/resources/it/unibz/inf/ontop/action/order-actions.ttl) · [查询和写映射](../../action/runtime/src/main/resources/it/unibz/inf/ontop/action/order-actions.yaml)

## 执行契约

1. 调用方传入已认证主体的租户、用户和角色。服务校验 `order_approver`、绝对目标 IRI、幂等键和可选备注。
2. 从 Action 数据源借用一条 JDBC 连接，建立 PostgreSQL `READ COMMITTED` 事务。用 `(tenant_id, actor_id, action_iri, idempotency_key)` 唯一键登记执行。登记和成功收据位于同一个业务事务中。
3. 使用受信租户和目标 IRI 绑定 SELECT，经 `TransactionalQueryExecutor` 获取唯一的订单 ID 和行版本（两个 `xsd:integer`，须可转换为 `BIGINT`）。用相同绑定执行 ASK 检查 `PENDING`。两个查询均使用上一步的同一条连接。
4. 执行参数化 UPDATE，再比较租户、订单 ID、行版本和 `PENDING` 状态，并将版本加一。零行返回 `WRITE_CONFLICT`。SQL NULL 表示调用方省略审批备注。
5. 写成功审计后由调用方的 Action 事务统一提交。成功审计包含执行 ID、订单 ID、原版本、结果版本及时间，执行记录提供动作、目标 IRI 和主体。查询条件、审计写入或 DML 失败会回滚本次全部变更。 [同连接查询入口](06-action-transaction-boundary.md) · [执行与审计 DDL](../../action/runtime/src/main/resources/it/unibz/inf/ontop/action/action-schema.sql)

同键请求在 PostgreSQL 唯一约束处串行化。命中已提交的登记后，用下一条读语句读取成功收据。相同目标、版本和备注摘要返回首次执行的 ID、订单 ID 和结果版本，载荷不同返回 `IDEMPOTENCY_CONFLICT`。HMAC-SHA-256 使用部署密钥，备注明文只进入业务列。密钥在重试窗口内必须稳定。 [幂等登记与收据](../../action/runtime/src/main/java/it/unibz/inf/ontop/action/ActionExecutionStore.java)

回滚会释放本次幂等占位，因此确定失败后可以用原键重试。调用 COMMIT 且结果未知时返回 `OUTCOME_UNKNOWN`。在具有相同持久化状态的主库上，用原键重试会等待仍在处理的事务，再读取已提交收据或在原事务回滚后取得执行资格。拒绝和失败尝试在业务事务退出后独立记录。 [执行与治理](04-execution-and-governance.md#幂等失败处理与历史)

## 接入与复现

- 新数据库安装当前 Action schema，旧审批库执行专用迁移并保留原 HMAC 密钥。Java 数据源提供同一 PostgreSQL 主库的干净写连接，数据库角色需要查询订单、更新审批相关列并读写 Action 登记与审计表。 [新库安装](../../action/runtime/src/main/resources/it/unibz/inf/ontop/action/action-schema.sql) · [旧库迁移](../../action/runtime/src/main/resources/it/unibz/inf/ontop/action/upgrade-order-approval.sql)
- 使用可重新加载的 Ontop 映射文件。样例表的唯一键是 `(tenant_id, order_id)`，读映射用 `https://example.org/orders/instance/{tenant_id}/{order_id}` 表示订单。第三方写入途径也要维护订单行版本。Action 专用 Ontop 配置可设定 `ontop.queryLogging=false` 与 `ontop.cache.query.size=0`。 [样例业务表](../../action/runtime/src/test/resources/order-approval/orders.sql) · [样例 OBDA 映射](../../action/runtime/src/test/resources/order-approval/orders.obda)

```java
var action = new OrderApprovalAction(writeDataSource, ontopConfiguration, stableDigestKey);
var principal = new ActionPrincipal("north", "reviewer-1", Set.of(OrderApprovalAction.REQUIRED_ROLE));
OrderApprovalResult result = action.approve(principal,
        "https://example.org/orders/instance/north/42", "approval-42", "已复核订单");
```

`ontopConfiguration` 是使用上述读映射的 `OntopStandaloneSQLConfiguration` 或其 OWLAPI 子类型。`stableDigestKey` 是部署方提供的至少 32 字节密钥。`OrderApprovalResult` 暴露执行 ID、订单 ID 和结果版本。调用方将认证后的主体传给入口，Action 内部执行角色权限和目标租户校验。

在独立的空 PostgreSQL 14 测试库上运行下列命令。测试创建并清理样例 `app` 和 `dy_action` schema，需要创建 schema 的权限。测试用户名默认为 `postgres`，可用 `ontop.test.postgresql.user` 设置。 [PostgreSQL 测试](../../action/runtime/src/test/java/it/unibz/inf/ontop/action/OrderApprovalPostgreSQLTest.java)

```sh
./mvnw -B -Pdy-ontop -pl action/runtime -am \
  -Dtest=OrderApprovalPostgreSQLTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dontop.test.postgresql.url=jdbc:postgresql://127.0.0.1:7777/dy_ontop_order_approval \
  -Dontop.test.postgresql.password="$PG_TEST_PASSWORD" test
```

7 项订单审批测试在 PostgreSQL 14.25 上通过，覆盖正常 Ontop SPARQL 入口观察审批结果、角色和租户隔离、ASK 拒绝、同版本竞争、审计失败回滚、同键并发和载荷冲突。提交应答丢失的用例分别验证实际提交和实际回滚后的原键重试。测试通过 JDBC 包装器控制并发时序和断线位置。 [完整 v1 验收](05-roadmap-and-testing.md#动态本体验收)
