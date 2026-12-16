# 整体技术架构

## 组件与依赖

保留本体、读映射与现有 Ontop 查询应用。独立发布 Action 定义和写映射，并用业务本体的类和属性 IRI 关联两者。Action 服务加载同一份版本化 OBDA 输入，复用 Ontop 的读侧推理和 SQL 生成。写入由动作专用 JDBC 执行器负责，数据库既是业务数据源，也是成功审计的提交边界。

```mermaid
flowchart TD
    client["业务应用"]
    sparql["现有查询入口<br/>SPARQL / RDF4J / OWLAPI"]
    engine["Ontop 查询引擎<br/>现有 JDBC 连接池"]
    obda["业务本体 · 读映射"]
    definitions["Action 定义 · 写映射 · 策略"]
    registry["ActionRegistry<br/>已发布的执行计划"]
    api["可选 Action API<br/>认证与历史"]
    service["ActionService<br/>参数、授权与规则"]
    txn["事务协调器<br/>Action 专用连接池"]
    selectask["Ontop 改写<br/>SELECT / ASK"]
    dml["PreparedStatement<br/>显式 DML"]
    ledger["执行记录<br/>审计事件"]
    pg[("PostgreSQL 主库<br/>业务数据与 Action 历史")]

    client --> sparql --> engine
    client --> api --> service --> txn
    obda --> engine
    obda --> selectask
    definitions --> registry --> service
    txn --> selectask --> pg
    txn --> dml --> pg
    txn --> ledger --> pg
    engine --> pg
```

应用内先提供 Java `ActionService`，随后提供独立 Spring Boot Action HTTP 应用。现有 `ontop endpoint` 继续服务 SPARQL。HTTP 和 Java 入口共用授权、事务与审计逻辑。HTTP 请求里只有 Action IRI、版本、目标 IRI、输入和幂等键，配置由部署方加载。

## 直接复用的模块和接口

| 现有模块 | 复用方式 | 源码入口 |
| --- | --- | --- |
| `ontop-model`、`ontop-obda-core`、`ontop-ontology-owlapi` | 对齐 RDF 类型、业务类 IRI 和本体中声明的签名。SELECT/ASK 的推理以现有 `OBDASpecification` 为准。Action 目录单独装载一次，以封闭模式校验动作契约。 | [规格接口](../../core/obda/src/main/java/it/unibz/inf/ontop/spec/OBDASpecification.java) · [OWL 2 QL 翻译](../../ontology/owlapi/src/main/java/it/unibz/inf/ontop/spec/ontology/owlapi/OWLAPITranslatorOWL2QL.java) |
| `ontop-mapping-native`、`ontop-mapping-r2rml`、`ontop-mapping-sql-all`、`ontop-system-sql-owlapi` | 用 `OntopSQLOWLAPIConfiguration` 复用读取配置、映射加载和规格构建。映射负责读取目标 IRI、主键、租户、版本和业务状态。 | [配置接口](../../engine/system/sql/owlapi/src/main/java/it/unibz/inf/ontop/injection/OntopSQLOWLAPIConfiguration.java) · [规格加载](../../engine/system/sql/owlapi/src/main/java/it/unibz/inf/ontop/injection/impl/OntopSQLOWLAPIConfigurationImpl.java#L40) |
| `ontop-kg-query`、`ontop-reformulation-core`、`ontop-reformulation-sql`、`ontop-optimization`、`ontop-rdb` | 构建 `RDF4JQueryFactory` 的 SELECT/ASK 查询，复用本体重写、展开、优化、数据库元数据和方言生成。SQL 写模板独立按 PostgreSQL 子集验证。 | [查询工厂](../../core/kg-query/src/main/java/it/unibz/inf/ontop/query/RDF4JQueryFactory.java) · [QueryReformulator](../../engine/reformulation/core/src/main/java/it/unibz/inf/ontop/answering/reformulation/QueryReformulator.java) · [SQL 方言](../../db/rdb/src/main/resources/it/unibz/inf/ontop/injection/sql-default.properties) |
| `ontop-system-core`、`ontop-system-sql-core` | 复用 `OntopStatement` 对可执行 IQ 的同步 SELECT/ASK 入口、`SQLQuestStatement` 及结果集类型和 RDF 后处理。由 Action 提供已经开启事务的 JDBC 连接。 | [OntopStatement](../../engine/system/core/src/main/java/it/unibz/inf/ontop/answering/connection/OntopStatement.java) · [同步 SELECT 入口](../../engine/system/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/QuestStatement.java#L136) · [SQL 实现](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/SQLQuestStatement.java#L164) |
| `ontop-rdf4j`、`ontop-owlapi`、`ontop-cli` | 继续提供原有查询 SDK 和命令。Action 测试用这些正常读入口验证提交产生的图谱变化与回滚前后一致性。 | [RDF4J Repository](../../binding/rdf4j/src/main/java/it/unibz/inf/ontop/rdf4j/repository/OntopRepository.java) · [OWLAPI](../../binding/owlapi/pom.xml) · [CLI](../../client/cli/pom.xml) |

## 拟新增 Maven 模块

沿用 `it.unibz.inf.ontop` groupId 与 reactor 版本，聚合模块 `action/pom.xml` 的 artifactId 为 `dy-ontop-action`，由根 POM 的可选 `dy-ontop` profile 纳入。依赖从上到下，Ontop 核心模块无需依赖 Action 模块。

| 路径与 artifactId | 职责 | 直接依赖方向 |
| --- | --- | --- |
| `action/model` · `dy-ontop-action-model` | `ActionDefinition`、目标和参数契约、请求与结果、稳定错误码、用例接口。用 Java 11 的不可变类型表示，并保留 RDF 术语语义。 | RDF value API。 |
| `action/mapping` · `dy-ontop-action-mapping` | RDF/Turtle 读取、封闭模式校验、版本化 YAML 解析、SPARQL/SQL 模板与 JDBC 参数槽编译，输出不可变计划。 | `action/model`、RDF4J Rio/SPARQL parser、Jackson YAML、JSqlParser。第三方版本沿用根 POM 管理，缺少的版本集中管理。 |
| `action/runtime` · `dy-ontop-action-runtime` | `ActionRegistry`、`ActionService`、SPARQL 适配、事务协调、SQL 参数转换、授权与规则策略、幂等和审计存储。业务表的示例迁移由测试 fixture 提供。 | `action/mapping`、`action/model`、用到的 `ontop-kg-query`／`ontop-reformulation-core`／`ontop-system-sql-core`／`ontop-system-sql-owlapi`、JDBC 池库。PostgreSQL 驱动由运行时依赖提供。 |
| `action/http` · `dy-ontop-action-http` | 可选的 Spring Boot 应用。HTTP DTO 和错误映射、认证适配、只读历史 API、运维就绪检查。 | `action/runtime`、`action/model`、Spring Boot。 |

## 拟修改的现有模块

| 修改位置 | 拟增内容及边界 |
| --- | --- |
| 根 `pom.xml` | 增加 `dy-ontop` profile 及必要的公共依赖版本管理。现有默认 reactor 和发布流程继续按原配置构建。 |
| `engine/system/sql/core` | 增加窄接口 `TransactionalQueryStatementFactory` 及 Guice 绑定，参数为调用方持有的 JDBC `Connection` 和 `QueryReformulator`。复用现有 SQL statement、类型工厂和结果转换。工厂只创建查询语句，关闭时只关语句。对坏连接直接报错。保持现有 `JDBCConnector`、pool selection、`SQLConnection` 和 PostgreSQL initializer 的查询行为。 |
| 现有测试与 CI 接线 | 增加一个 Action 构建及 PostgreSQL 集成测试任务，保留现有测试入口。首先在新模块内复用 H2/PG fixture 模式。只在确需共用资源时调整测试模块。 |

`TransactionalQueryStatementFactory` 对已有 SQL 模块是增量接口。实现用调用方连接创建 `TYPE_FORWARD_ONLY`／`CONCUR_READ_ONLY` 的 JDBC statement，并给 `SQLQuestStatement` 注入只执行 `Statement.close()` 的 finalizer。Action 侧用每次查询的 `QueryContext`、`QueryLogger` 调用 `reformulateIntoNativeQuery(..., false)`，同步调用可执行 IQ 的 SELECT/ASK 入口，并在事务结束前关闭结果集。这样保留 RDF 重建语义，避开 Repository 重新借连接、旧 SELECT/ASK 工作线程的中断行为，以及 PostgreSQL 查询终结器的隐式提交。 [同步 IQ 执行](../../engine/system/core/src/main/java/it/unibz/inf/ontop/answering/connection/OntopStatement.java) · [SQLQuestStatement](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/SQLQuestStatement.java#L146) · [PostgreSQL 终结器](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/PostgresJDBCStatementInitializer.java#L28)

独立 `ActionConfiguration` 负责装配目录、策略、迁移版本、限额和写池，采用与 Ontop 一致的构造注入方式。查询配置通过 `OntopSQLOWLAPIConfiguration` 创建 Guice injector，发布包只构建一次 query reformulator。写池使用单独的 JDBC 凭据与生命周期，允许复用 HikariCP 库。读侧元数据装载可用只读凭据，Action 内的实际查询和写入共用主库写连接。写身份只拥有计划需要的读权限和指定关系的 DML 权限。配置使用同一已注册数据源、数据库和 schema 版本，启动时校验驱动、主库角色及版本。Action 查询依赖本库事务内可见的关系和受审核的读映射。数据源别名来自部署配置，调用方无权指定连接。

## 发布与向后兼容

- 将业务 ontology/OBDA 输入、Action 定义与映射、策略版本和数据库 schema 版本作为一次不可变发布。装载时验证 Action IRI 和版本、目标类、参数、模板和策略引用，并绑定到同批次的 OBDA 规格。无效发布使 Action 服务就绪检查失败。首版通过重启切换，每次调用固定已装载的发布版本。
- 现有 Java/RDF4J/OWLAPI API、`/sparql`、CLI、配置键、`.obda` 及 R2RML 文件继续使用原契约。SPARQL Update 沿用 Repository 的只读处理。默认 Maven 构建和 Ontop distribution 无需 Action 模块或业务库迁移。启用时单独安装 Action 服务和审计表。
- Action 调用读取主库当前数据。若通过独立 SPARQL 服务、HTTP 缓存或异步副本读取结果，可见性遵循该读服务配置。普通行变更可以复用 Ontop 的 IQ 计划，新的查询仍访问数据库。涉及 schema、产出谓词/类的元映射、ontology、lens 或规则变更时，重建配置与 reformulator，避免复用旧规格的计划。
- Action 读适配为每次调用创建稳定的 RDF 绑定集，保持查询缓存键不变。首版使用独立的 reformulator 实例并关闭其计划缓存及带值的日志，降低参数和权限上下文驻留风险。后续启用缓存前验证键覆盖业务租户、身份、绑定和值所用的配置版本。 [缓存键](../../engine/reformulation/core/src/main/java/it/unibz/inf/ontop/answering/reformulation/impl/GuiceBasedQueryCache.java#L22) · [日志和缓存默认值](../../engine/reformulation/core/src/main/resources/it/unibz/inf/ontop/injection/reformulation-default.properties)
- 首版支持单请求、单目标和单 PostgreSQL 主库事务，业务 SQL 来自显式审核的参数化映射。后续数据库方言独立认证 JDBC 类型、行数语义、隔离级别和提交失败行为。多库事务、通用视图更新、以任意 RDF 变更推导 SQL 属于另行评审的能力。
