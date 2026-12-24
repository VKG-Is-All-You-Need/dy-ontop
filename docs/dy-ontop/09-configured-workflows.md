# 可配置的 Agent 和自动化

从 `server.properties` 加载业务本体、Ontop 读映射、Action 定义、写映射及可选工作流文件。修改工作流 YAML 后可用 `--check` 核对配置，再重启服务启用。浏览器演示使用同一份订单工作流示例，可以下载 Java 服务支持的 JSON 配置。 [工作流样例](../../action/examples/orders/workflows.yaml) · [启动配置](../../action/examples/orders/server.properties)

## 安装和配置

按原流程构建 Java 11 或 17 的 HTTP JAR，配置 Bearer 身份文件、`DY_ACTION_JDBC_PASSWORD` 和稳定的 `DY_ACTION_HMAC_KEY`。使用已有的订单库时执行下方唯一一项新增迁移。新库先安装原业务和 Action 表。 [初始化与身份配置](08-dynamic-ontology-v1.md#安装与启动)

```sh
./mvnw -B -ntp -Pdy-ontop -pl action/http -am -DskipTests package

psql "$PG_ACTION_ADMIN_URL" -v ON_ERROR_STOP=1 --single-transaction \
  -f action/runtime/src/main/resources/it/unibz/inf/ontop/action/workflow-schema.sql
```

原有数据库角色授权之外，运行角色需要在 `dy_action.agent_plan` 和 `dy_action.automation_rule` 上有 `SELECT` 与 `INSERT`，并在 `dy_action.automation_run` 上有 `SELECT`、`INSERT` 和 `UPDATE`。部署身份继续由 `identities.file` 提供，同一个租户和操作者的多个令牌必须使用一致的角色。

在 `server.properties` 取消工作流设置的注释。相对路径以该 properties 文件所在目录为基准。`workflows.file` 接受 YAML 和同结构的 JSON，格式随 Dynamic Ontop 的 `schemaVersion` 演进。`--check` 读取配置、编译映射并校验数据库表和身份文件，之后退出。

```properties
workflows.file=workflows.yaml
workflow.poll-interval-ms=500
```

```sh
JAR=action/http/target/dy-ontop-action-http-5.6.0-SNAPSHOT.jar
CONF=action/examples/orders/server.properties
java -jar "$JAR" --check "$CONF"
java -jar "$JAR" "$CONF"
```

| 配置 | 内容 |
| --- | --- |
| `schemaVersion`、`ontology` | 工作流格式版本当前为 `1`，`ontology` 是 Foundry v2 路径中的本体名称。 |
| `actionTypes` | 公共 `apiName` 映射到已发布的 `actionIri` 和 `actionVersion`。`targetParameter` 使用单值业务键。`targetIriTemplate` 以 `/{tenant}/{key}` 结尾，创建动作的模板与已发布的 IRI 规则一致。可用 `parameterDefaults` 给对象建议填入非目标参数，服务按 Action 的类型与约束校验默认值。 |
| `agents` | 每个 Agent 绑定一个已有对象 Action、允许使用 Agent 的 `roles` 和固定的可选 `actionInputs`。运行时还核验 Action 自身的角色策略。 |
| `automations` | 用 `trigger.type: objectAdded` 引用创建动作，用可选的 `condition.minimumPrimaryKey` 筛选整数键，`effect.type: action` 指定同类已有对象的写回动作及静态参数。`enabled` 控制订阅是否运行。 |

## Foundry v2 Action 调用

对照官方 SDK 的同步 `apply`，支持 `parameters`、`options.mode` 和 `options.returnEdits`。`mode` 可取 `VALIDATE_ONLY` 或 `VALIDATE_AND_EXECUTE`，默认执行。`returnEdits` 可取 `NONE` 或 `ALL_V2_WITH_DELETIONS`，返回目标对象的增、改、删信息。提交结果由响应中的 `validation.result` 表示，业务前置条件拒绝时为 `INVALID`。`X-Dy-Validation-Code` 提供 Dynamic Ontop 的具体拒绝原因。这个协议入口覆盖已声明的单对象同步 Action。 [Foundry Action API](https://github.com/palantir/foundry-platform-typescript/blob/cc3e6fd34a298f1efc4f57cc35fdb76746e6594f/packages/foundry.ontologies/src/v2/public/Action.ts#L47) · [OSDK 请求与编辑结果](https://github.com/palantir/osdk-ts/blob/555023ea459b87fd4550fd858d727a06cd2ffac0/packages/client/src/actions/applyAction.ts#L178)

```sh
BASE=http://127.0.0.1:8090
curl --fail-with-body "$BASE/api/v2/ontologies/orders/actions/approveOrder/apply" \
  -H "Authorization: Bearer $ACTION_TOKEN" -H 'Content-Type: application/json' \
  --data '{"parameters":{"order":42},"options":{"mode":"VALIDATE_ONLY"}}'
```

把 `mode` 改为 `VALIDATE_AND_EXECUTE` 即可执行。整型键可用整数或十进制字符串传递。需要重试写入时，请发送稳定的 `Idempotency-Key`。提交后用响应头 `X-Dy-Execution-Id` 在原审计接口查找收据。原 `/v1/action-executions` 路径和请求格式继续适用。

Dynamic Ontop 的审阅确认扩展通过 HTTP 头传递。预检通过时返回 `X-Dy-Action-Revision`，已有对象还返回 `X-Dy-Reviewed-Version`。Studio 在确认时连同原参数、这两个返回头和 `Idempotency-Key` 一起提交。服务按照当前操作者、目标 IRI、已发布 Action 与类型化输入核对审阅指纹，进入写事务后再次检查行版本。收到 `WRITE_CONFLICT` 后需重新预检。重试同一次确认时复用原版本与幂等键。

## 对象建议

向 `POST /v1/action-suggestions` 发送 `{"targetIri":"https://example.org/orders/instance/north/42"}`。服务使用当前身份的租户匹配目标 IRI 模板，并从匹配结果还原业务键。候选动作来自同一发布目录和权限配置。服务对参数齐全的候选执行真实预检，分别返回 `READY` 或 `BLOCKED`。需要补充必填值的候选返回 `INPUT_REQUIRED`。

建议携带类型化参数和发布版本。已通过预检的建议附带审阅指纹与行版本，供随后明确确认。审批样例用 `parameterDefaults.note` 提供可核对的默认备注。已有客户端的普通 `apply`、Agent 和自动化继续使用各自的入参。 [Studio 对象建议](11-studio.md#从查询结果找到适用的-action)

## Agent 审阅和 Automate

| 入口 | 用法 |
| --- | --- |
| `GET /v1/workflows` | 查看当前身份的 Action 别名、发布版本、目标类型和参数名、RDF 数据类型及必填约束，以及相关 Agent 和自动化规则。 |
| `POST /v1/agents/approvalAssistant/plans` | 提交 `{"parameters":{"order":42}}`，返回 `planId` 和 `reviewedVersion`。成功预检会持久化计划，业务行保持预检时的状态。 |
| `POST /v1/agents/approvalAssistant/plans/{planId}/apply` | 用同一操作者以空请求体确认。重试返回原收据。行版本已变化时返回 `WRITE_CONFLICT`，应重新预检。 |
| `GET /v1/automation-runs?limit=50` | 查看作用域内的运行结果、来源与效果执行 ID。与 Action 历史使用相同的个人和租户审计范围。 |

对样例的 `createOrder` 调用 Foundry v2 `apply`，传入 `{"parameters":{"orderId":1001}}`。启用的 `approveNewOrders` 从 PostgreSQL 成功审计读取已提交的创建事件，并以发起人的当前角色执行审批。创建与审批分别提交，审批请求固定使用来源记录的行版本。低于 `minimumPrimaryKey` 的订单记录为 `SKIPPED`。每个规则修订和来源执行 ID 只登记一个运行，工作进程故障后可以按同一效果键恢复。相同修订重启或停用后重新启用时，会补齐从首次启用时间起登记且已提交的事件。修改阈值或效果会产生新修订。 [Object Sentinel 的事件与效果定义](https://github.com/palantir/osdk-ts/blob/555023ea459b87fd4550fd858d727a06cd2ffac0/packages/client.unstable/src/generated/object-sentinel/api/__components.ts) · [Foundry 执行摘要](https://github.com/palantir/foundry-platform-typescript/blob/cc3e6fd34a298f1efc4f57cc35fdb76746e6594f/packages/foundry.observability/src/v2/public/Resource.ts)

Agent 在这个部署中编排已配置的预检和确认流程。`agent_plan`、`automation_rule`、`automation_run` 是 Dynamic Ontop 的 PostgreSQL 执行状态。自动审批采用当前规则修订中的配置，并在写事务中再次检查权限、版本和 ASK。

## 部署验收

```sh
./mvnw -B -ntp -Pdy-ontop -pl action/http -am \
  -Dtest=ActionRegistryTest,DynamicActionPostgreSQLTest,OrderApprovalPostgreSQLTest,TransactionalQueryPostgreSQLTest,ActionHttpPostgreSQLTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dontop.test.postgresql.url="$PG_TEST_JDBC_URL" \
  -Dontop.test.postgresql.password="$PG_TEST_PASSWORD" verify
```

JDK 11 上通过 26 项测试，其中 22 项使用 PostgreSQL。另用独立库和受限数据库角色部署了打包后的 JAR。测试只修改 YAML，将审批阈值改到 `1500`，验证 `1400` 保持待审批、`1501` 自动审批，并确认重启后同键重放保持原执行 ID。用 Palantir 的 `@osdk/foundry.ontologies` 2.94.0 调用同一服务，验证预检、创建、审批和删除的响应。 [PostgreSQL HTTP 测试](../../action/http/src/test/java/it/unibz/inf/ontop/action/http/ActionHttpPostgreSQLTest.java)
