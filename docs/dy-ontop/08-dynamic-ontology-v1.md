# 动态本体 v1

Dynamic Ontop 用 Turtle 定义业务本体中的 Action，再用 YAML 绑定显式 SQL。应用可以继续通过原有 SPARQL 接口发现对象，通过 Java 或独立 HTTP 服务执行 Action，并按权限查询历史。订单样例发布 `createOrder`、`approveOrder` 和 `deleteOrder` 三个 `1.0.0` 版本，覆盖 `INSERT`、`UPDATE`、`DELETE` 和同事务的多步写入。 [Action 定义](../../action/runtime/src/main/resources/it/unibz/inf/ontop/action/order-actions.ttl) · [写映射](../../action/runtime/src/main/resources/it/unibz/inf/ontop/action/order-actions.yaml) · [读取映射](../../action/examples/orders/orders.obda)

## 安装与启动

在仓库根目录用 JDK 11 或 17 构建可选 HTTP 应用。Maven 默认构建继续生成原有 Ontop 模块和发行包。 [模块架构](02-architecture.md#action-maven-模块)

```sh
./mvnw -B -ntp -Pdy-ontop -pl action/http -am -DskipTests package
```

在空的 PostgreSQL 14 样例数据库中安装订单表和 Action schema。`PG_ACTION_ADMIN_URL` 指向这一个样例库，迁移角色需要创建 schema 的权限。

```sh
psql "$PG_ACTION_ADMIN_URL" -v ON_ERROR_STOP=1 --single-transaction \
  -f action/examples/orders/orders.sql \
  -f action/runtime/src/main/resources/it/unibz/inf/ontop/action/action-schema.sql
```

已有订单审批数据库使用一次性 `upgrade-order-approval.sql`。此迁移保留成功审计、执行 ID 和幂等登记。继续使用原 HMAC 密钥可重放现有收据。既有业务库的创建或删除动作需要对照业务 schema 审核键及版本约束。 [旧库迁移](../../action/runtime/src/main/resources/it/unibz/inf/ontop/action/upgrade-order-approval.sql)

服务配置使用 JDK properties 格式，文件路径相对于 `server.properties`。设置 `data-source`、JDBC URL 和用户名、业务本体、`.obda` 或 R2RML 读映射、Action 定义、YAML 写映射及身份映射文件。服务启动时验证本体签名、关系、主目标复合主键和审计表，并在可写主库上装配查询引擎。默认监听 `127.0.0.1:8090`。连接池默认最多 8 条连接，等待取连接上限 5 秒，数据库 statement 和 lock 超时分别为 30 秒与 10 秒。 [样例配置](../../action/examples/orders/server.properties)

将数据库密码置于 `DY_ACTION_JDBC_PASSWORD`。`DY_ACTION_HMAC_KEY` 用 Base64 表示至少 32 字节部署密钥，保留期内各实例共用同一密钥。为每个 HTTP 主体生成独立的 256 位随机 Bearer token，例如 `openssl rand -hex 32`。客户端保管 token，服务端身份文件保存其小写 SHA-256 十六进制摘要。

```properties
<64位小写十六进制摘要>=north|reviewer|order_editor,order_approver,action_history
```

下面使用仓库中的样例配置。将 `jdbc.url` 和 `jdbc.user` 指向已安装样例的库和运行角色，并让 `identities.file` 指向部署方维护的身份文件。远程访问通过部署方配置的 TLS 入口接入。

```sh
java -jar action/http/target/dy-ontop-action-http-5.6.0-SNAPSHOT.jar \
  action/examples/orders/server.properties
```

订单样例运行角色需要两个 schema 的 `USAGE`，`app.orders` 的 `SELECT`、`INSERT`、`UPDATE`、`DELETE`，`app.order_notes` 和 `app.order_identities` 的 `INSERT`，以及三个 `dy_action` 表的 `SELECT`、`INSERT`。在独立角色下执行迁移和审计保留作业。已有 Ontop 查询服务可使用自己的只读账号。

用 `workflows.file` 可以在这套部署里加载 Agent、Automate 和 Foundry v2 Action 适配。 [工作流配置与部署](09-configured-workflows.md)

## 调用 API

每个请求使用 `Authorization: Bearer <token>`。写请求提供 `Content-Type: application/json` 与单个 `Idempotency-Key`。

| 入口 | 行为 |
| --- | --- |
| `GET /v1/action-types` | 列出当前调用者可执行的 Action 版本、目标类、目标模式和输入类型。 |
| `POST /v1/action-executions` | 执行一个指定版本的 Action，返回执行 ID、类型化目标键、目标 IRI、版本和各步骤影响行数。 |
| `GET /v1/action-executions?limit=50&offset=0` | 按时间与执行 ID 降序查询当前身份可见的历史，`limit` 可取 `1` 至 `200`。 |
| `GET /v1/action-executions/{executionId}` | 读取可见的单条成功收据或尝试事件。 |

以下调用审批样例订单 `north/42`。样例默认订单版本为 `7`，首次成功返回版本 `8`。使用原幂等键与同一载荷可取回相同收据。 `inputs` 中的字面量使用 `lexical` 与 `datatype`，IRI 使用 `iri`。 [调用和错误契约](04-execution-and-governance.md)

```sh
curl --fail-with-body http://127.0.0.1:8090/v1/action-executions \
  -H "Authorization: Bearer $ACTION_TOKEN" \
  -H 'Idempotency-Key: approve-42-v1' \
  -H 'Content-Type: application/json' \
  --data '{
    "actionIri": "https://example.org/orders/approveOrder",
    "actionVersion": "1.0.0",
    "targetIri": "https://example.org/orders/instance/north/42",
    "inputs": {
      "note": {"lexical": "已复核订单", "datatype": "http://www.w3.org/2001/XMLSchema#string"}
    }
  }'
```

`createOrder` 需要传入 `orderId` 类型为 `xsd:integer` 的输入，目标 IRI 包含已认证租户和该订单号。创建动作写入订单及关联说明，形成一个事务。`deleteOrder` 使用 `inputs: {}`，对 `PENDING` 订单执行带租户、业务键和版本保护的删除。订单键保留防止另一个实体复用旧 IRI。动作结果通过原有 Ontop SPARQL 查询读取时，遵循读服务所用数据库的提交可见性。

Java 应用用 `ActionRegistry.load` 装载一个发布目录，调用 `validateVocabulary` 和 `validateDatabase` 校验部署对象，再用连接池、Ontop 配置、目录和摘要密钥构造 `ActionService`。调用者由应用认证，转换成 `ActionPrincipal` 后使用同一个 `execute`／`history` 契约。 [Java 入口](../../action/runtime/src/main/java/it/unibz/inf/ontop/action/ActionService.java) · [目录装载](../../action/runtime/src/main/java/it/unibz/inf/ontop/action/ActionRegistry.java)

## 发布和维护

- 为新动作用现有业务本体的类和属性定义目标、参数与 ASK，在 YAML 中审核部署角色、SELECT、固定写表、类型化 JDBC 槽、每步行数和并发保护。用同一数据源的实库 fixture 验证读映射的对象身份和物理键一致。业务状态的 ASK 条件应同时受到 DML 条件或数据库约束保护。 [模型与映射语言](03-action-model-and-mapping.md)
- 以 `(actionIri, actionVersion)` 发布不可变契约。变更发布新版本并重启应用加载，重放窗口内保留旧版记录和可执行契约。身份文件与角色变更随重启生效。`action_history` 查看个人历史，`action_auditor` 查看同租户历史。
- `202 OUTCOME_UNKNOWN` 由调用方用相同的租户、主体、Action 版本、幂等键和输入重试。故障转移前后应确认持久化状态连续。确定失败和拒绝尝试的独立审计受数据库可用性约束。 [重放细节](04-execution-and-governance.md#幂等失败处理与历史)
- v1 的写入边界是单目标、单 PostgreSQL 主库事务和已审核的显式 SQL。HTTP 身份接入采用部署方管理的静态 Bearer 摘要。连接池参数为每条语句和每次锁等待限时。Java 嵌入部署由调用方配置连接池及日志脱敏。

[测试命令与验收范围](05-roadmap-and-testing.md#动态本体验收)
