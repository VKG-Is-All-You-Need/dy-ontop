# Action 模型与映射语言

Action 的语义定义用 Turtle 表示。它与业务本体共享类和属性 IRI，保存在独立文件（例如 `actions.ttl`）中，加载为受信的 Action 目录。物理映射用版本化 YAML（例如 `actions.mapping.yaml`）表示。SQL 作者显式写出事务内的每条 DML，业务方可以审核目标表、条件和影响行数。

## 语义模型

一个定义表示为 `A = (iri, version, target, parameters, guards, policy)`，其中 `(iri, version)` 是目录主键。

| 元素 | v1 契约 |
| --- | --- |
| `iri`、`version` | 全局唯一的动作 IRI 与明确的版本字符串，如 `1.0.0`。一旦发布，已发布键对应的语义定义、写入效果和策略引用保持可追溯。变更生效契约时发布新版本。 |
| `target` | 一个目标类 IRI，一个模式（`Existing` 或 `Create`），一个键参数名。已有对象另外声明租户、业务键和版本的映射属性 IRI，以及版本参数名。创建目标声明已注册的 IRI 生成规则。 |
| `parameters` | 以名称索引，每个参数有来源（`Input` 或 `Derived`）、必填性、IRI 或 RDF 字面量类型，及可选的枚举、长度和范围约束。名称为 `[A-Za-z_][A-Za-z0-9_]*`。保留 `target`（目标 IRI）、`tenant`（认证租户）和 `actor`（认证主体），由服务端创建。 |
| `guards` | 按声明顺序执行的 ASK 列表。每项指定稳定名称、SPARQL 查询、允许取用的参数名。全部返回 `true` 才满足语义前置条件。 |
| `policy` | 一个已发布的策略 IRI，用于鉴定调用权限、租户、目标对象权限及业务约束。动作使用固定的策略实现和版本。 |

在 RDF 中，每个 `dy:Action` 有一个 `dy:actionIri`、`dy:version`、`dy:target`、`dy:policy` 和 `dy:preconditions`。`dy:preconditions` 是 RDF 列表，无前置条件时取 `rdf:nil`。`dy:parameter` 可重复，每个参数节点有一个名称、来源和必填标志。`dy:datatype`（字面量）与 `dy:termKind dy:IRI`（IRI）二选一。约束可用 `dy:allowedValue`、`dy:minInclusive`、`dy:maxInclusive`、`dy:maxLength`，适用性按声明类型校验。

发布时用 RDF4J Rio 读取 RDF，再以封闭模式校验字段、基数和跨文件引用。OWL 推理供业务查询使用。HTTP 应用装载时比对目标类和声明的属性与业务本体签名，并构建现有 Ontop 读映射。每次调用在绑定 RDF 参数之后执行查询改写。

令 `ρ` 为可信上下文、经校验的请求输入和 SELECT 派生结果的并集，这三类名称互不重叠。在同一个业务事务内，执行条件等于 `授权(A, ρ) ∧ 参数有效(A, ρ) ∧ 所有 ASK(A, ρ)`。条件成立后，按映射顺序执行 `SQL₁(ρ), …, SQLₙ(ρ)`，每一步都要满足自身的受影响行数约束。业务数据和成功审计只在同次提交中生效。SELECT 与各 ASK 的数据库可见性由事务隔离级别决定，写入时的竞争由 SQL 守卫和数据库约束裁决。

### 目标解析与参数绑定

- `Existing` 从当前虚拟图谱定位对象。预定义 SELECT 的顶层必选图模式包含 `?target a <目标类>`、`?target <租户属性> ?tenant`、`?target <键属性> ?业务键` 和 `?target <版本属性> ?版本`，后三个属性取定义中的声明。键和版本是必填派生参数。目标按 RDF 查询语义确定，业务键通过投影返回。
- `Create` 的键是必填输入，由 `dy:iriRule` 指定的注册规则使用可信租户和类型化键构造目标 IRI。请求携带的目标 IRI 必须和生成值一致。首版 Create 参数来自请求及可信上下文，可在已授权范围内检查 ASK，由数据库唯一约束裁决并发创建。
- SELECT 通过现有 `RDF4JQueryFactory.createSelectQuery` 的 `BindingSet` 绑定输入和保留变量。ASK 使用同样的机制，可以绑定已求值的派生参数。所有声明为外部绑定的变量都必须在执行该查询前有值。v1 将可选参数限制在 SQL 绑定中使用，避免缺失的外部变量扩大查询范围。每次调用创建独立的绑定快照。查询发布时解析，绑定值作为 RDF 项传递。SELECT 的必选锚点必须始终约束结果。首版查询限制为本地默认图、受限的图模式和过滤条件，查询校验拒绝 `SERVICE`、自定义 dataset、可跳过锚点的 `UNION` 和遮蔽外部变量的子查询。 [绑定工厂](../../core/kg-query/src/main/java/it/unibz/inf/ontop/query/RDF4JQueryFactory.java) · [外部项转换](../../core/kg-query/src/main/java/it/unibz/inf/ontop/query/translation/impl/RDF4JQueryTranslatorImpl.java#L121)
- SELECT 结果要求恰好一个 solution。零行表示当前租户范围内目标不可用，读取第二行即判为歧义。发布校验拒绝掩盖歧义的 `LIMIT 1`、`DISTINCT` 和聚合。投影必须覆盖且仅包含约定的派生变量。必填派生量未绑定、类型不符或越界时终止执行。可选量未绑定保留其缺失状态。
- ASK 的 `false` 表示该查询未确认可执行条件，与查询错误或超时使用不同状态码。影响提交的约束还需由 DML 条件、数据库约束或受保护的行加锁落实，见[并发与业务规则](04-execution-and-governance.md#并发与业务规则)。

### 映射文法与装配

```text
MappingFile  := { schemaVersion, relations, policies, iriRules?, mappings: [ActionMapping, ...] }
Relation     := { tenantColumn, keyColumn, versionColumn? }
Policy       := { roles: [roleName, ...] }
ActionMapping := { actionIri, actionVersion, dataSource, dialect, bindings?, steps }
Bindings     := { select, inputs: [parameterName, ...], outputs: { parameterName: variableName, ... } }
Step         := { id, operation, sql, parameters: [Slot, ...], expectedRows: { min, max } }
Slot         := { parameter, jdbcType, onAbsent? }
```

映射键为 `(actionIri, actionVersion, dataSource, dialect)`，每个启用的 Action 版本在本次发布的数据源和方言下恰有一个匹配。首版 `schemaVersion: 1`，`dialect: postgresql`。YAML 文件为单文档，字段和类型固定，拒绝重复键、未知键、显式标签和别名。`Existing` 必须声明 `bindings`，`Create` 省略该字段。`bindings.inputs` 只引用可在 SELECT 前确定的必填输入或保留变量，`outputs` 的键对应派生参数。变量名不含 `?`。步骤顺序按 YAML 列表声明，每步 ID 在映射内唯一。`relations` 以物理表名为键，目标表必须声明版本列。`policies` 将策略 IRI 映射到允许角色集合，命中任一角色即可。`iriRules` 将创建规则 IRI 映射到包含 `{tenant}` 与 `{key}` 的绝对 IRI 模板，槽值按 R2RML 规则编码。部署映射负责保证同一目标在读、写两侧得到一致的 IRI 和键。

- `operation` 为 `INSERT`、`UPDATE` 或 `DELETE`。SQL 解析器要求一条完整的 PostgreSQL 子集语句。支持带固定列清单的单行 `INSERT ... VALUES`，以及带 `WHERE 列 = 值` 等值条件的 `UPDATE` 和 `DELETE`，多项条件以 `AND` 连接。目标表必须指定 schema，标识符使用非引号形式。赋值支持 `?`、受限字面量或 `列 + 1`，字符串字面量内的问号按普通字符处理。SQL 注释、函数、子查询、批次、事务控制与 `RETURNING` 超出首版子集。
- `parameters` 按 JDBC `?` 的出现顺序绑定。每个参数槽引用该动作已声明的参数，或来自受信上下文的保留变量，可重复引用同一参数。SQL 解析器验证槽数和位置，字段名、表名、库名与 SQL 文本在发布时确定。
- v1 支持绝对 IRI 和 `xsd:string`、`xsd:boolean`、`xsd:integer`、`xsd:decimal`、无时区的 `xsd:date`、有时区的 `xsd:dateTime`。根据槽的 JDBC 类型显式转换，例如 `xsd:integer` 到 `INTEGER`／`BIGINT` 时检查范围，`xsd:decimal` 以 `BigDecimal` 绑定，时间戳转 `TIMESTAMP_WITH_TIMEZONE`。PostgreSQL 列定义决定存储精度。输入 JSON 对字面量以词法字符串加类型传递。可选量缺失且被 SQL 使用时，映射须声明 `onAbsent: setNull`。显式 JSON `null` 视为非法输入。
- `expectedRows` 是 JDBC 受影响行数的闭区间，`0 <= min <= max`，且 `max` 受发布限额约束。目标创建、更新和删除的主步骤使用 `min: 1, max: 1`。若目标更新或删除返回零行，按并发或前置条件变化处理。超出上限造成整个动作回滚。触发器和级联效果需要单独审核，JDBC 行数只验证当前语句报告的行数。
- HTTP 应用启动时核对数据库主库状态、所用关系、租户列、键列、版本列及主目标的复合主键。发布评审检查角色的实际数据库权限、版本维护约束和业务规则与 WHERE／数据库约束的一致性。 [部署契约](08-dynamic-ontology-v1.md#发布和维护)

## 订单审批示例

业务本体声明 `ex:Order` 及相关属性。物理表 `app.orders` 以 `(tenant_id, order_id)` 唯一定位记录，`row_version` 为非空整数，`decision_note` 可空。`ex:approveOrderPolicy` 在部署策略里授权本租户的 `order_approver`。已有 `.obda` 读映射可以写成如下形式。

```obda
[PrefixDeclaration]
ex:  https://example.org/orders/
xsd: http://www.w3.org/2001/XMLSchema#

[MappingDeclaration] @collection [[
mappingId  ReadOrder
target     ex:instance/{tenant_id}/{order_id} a ex:Order ; ex:tenant {tenant_id}^^xsd:string ; ex:orderId {order_id}^^xsd:integer ; ex:rowVersion {row_version}^^xsd:integer ; ex:status {status}^^xsd:string .
source     SELECT tenant_id, order_id, row_version, status FROM app.orders
]]
```

```turtle
@prefix dy: <https://example.org/dy-ontop/action#> .
@prefix ex: <https://example.org/orders/> .
@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .

ex:approveOrderV1 a dy:Action ;
    dy:actionIri ex:approveOrder ;
    dy:version "1.0.0" ;
    dy:target [
        dy:class ex:Order ;
        dy:mode dy:Existing ;
        dy:tenantPredicate ex:tenant ;
        dy:keyPredicate ex:orderId ;
        dy:keyParameter "orderId" ;
        dy:versionPredicate ex:rowVersion ;
        dy:versionParameter "rowVersion"
    ] ;
    dy:parameter
        [ dy:name "note" ; dy:source dy:Input ;
          dy:datatype xsd:string ; dy:required false ; dy:maxLength 500 ],
        [ dy:name "orderId" ; dy:source dy:Derived ;
          dy:datatype xsd:integer ; dy:required true ],
        [ dy:name "rowVersion" ; dy:source dy:Derived ;
          dy:datatype xsd:integer ; dy:required true ] ;
    dy:preconditions (
        [ dy:name "pending" ; dy:uses "target", "tenant" ;
          dy:ask """
PREFIX ex: <https://example.org/orders/>
ASK {
    ?target a ex:Order ;
        ex:tenant ?tenant ;
        ex:status "PENDING" .
}
""" ]
    ) ;
    dy:policy ex:approveOrderPolicy .
```

```yaml
schemaVersion: 1
relations:
  app.orders: { tenantColumn: tenant_id, keyColumn: order_id, versionColumn: row_version }
policies:
  https://example.org/orders/approveOrderPolicy: { roles: [order_approver] }
mappings:
  - actionIri: https://example.org/orders/approveOrder
    actionVersion: "1.0.0"
    dataSource: orders
    dialect: postgresql
    bindings:
      inputs: [target, tenant]
      outputs:
        orderId: orderId
        rowVersion: rowVersion
      select: |
        PREFIX ex: <https://example.org/orders/>
        SELECT ?orderId ?rowVersion WHERE {
          ?target a ex:Order ;
            ex:tenant ?tenant ;
            ex:orderId ?orderId ;
            ex:rowVersion ?rowVersion .
        }
    steps:
      - id: approve
        operation: UPDATE
        sql: |
          UPDATE app.orders
             SET status = 'APPROVED',
                 decision_note = ?,
                 row_version = row_version + 1
           WHERE tenant_id = ?
             AND order_id = ?
             AND row_version = ?
             AND status = 'PENDING'
        parameters:
          - { parameter: note, jdbcType: VARCHAR, onAbsent: setNull }
          - { parameter: tenant, jdbcType: VARCHAR }
          - { parameter: orderId, jdbcType: BIGINT }
          - { parameter: rowVersion, jdbcType: BIGINT }
        expectedRows: { min: 1, max: 1 }
```

调用 `POST /v1/action-executions` 时，HTTP 层从认证内容获取 `tenant` 和 `actor`，并读取独立的 `Idempotency-Key` header。以下请求指定订单目标和人工备注。

```json
{
  "actionIri": "https://example.org/orders/approveOrder",
  "actionVersion": "1.0.0",
  "targetIri": "https://example.org/orders/instance/north/42",
  "inputs": {
    "note": {
      "lexical": "已复核订单资料",
      "datatype": "http://www.w3.org/2001/XMLSchema#string"
    }
  }
}
```

执行时用可信租户 `north` 和目标 IRI 绑定 SELECT。例如得到订单键 `42`、版本 `7`，ASK 确认状态为 `PENDING`。DML 再次比较同租户、同订单、同版本和状态，成功后版本变为 `8`。省略 `note` 会按映射把 `decision_note` 设置为 SQL NULL。成功后用当前 SPARQL 查询可观察 `ex:status` 的变化。若目的是创建或删除对象，沿用相同契约，主步骤分别使用显式 INSERT 或带身份和版本保护的 DELETE。
