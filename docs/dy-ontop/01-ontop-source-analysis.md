# Ontop 源码分析

基线为本仓库 `version5` 的 `efeac43a26e834727a23d771a77f304c5a8d08db`。以下模块名、调用顺序与配置默认值来自该提交。模块清单按各级 POM 的 `<modules>` 递归统计，依赖方向按模块的实际 Maven 依赖和源码调用核对。 [根 POM](../../pom.xml)

## Maven reactor

根坐标为 `it.unibz.inf.ontop:ontop:5.6.0-SNAPSHOT`。reactor 共有 48 个 POM，含 15 个 `pom` 聚合器和 33 个 `jar` 模块。聚合关系负责构建项目，`dependencyManagement` 负责版本，子模块的 `dependencies` 决定实际依赖边。根 POM 的 Java 源码和目标级别为 11，GitHub CI 使用 JDK 11 和 17。根 POM 的 `plugin`、`asset-*` 和 `release` 等 profile 改变打包或发布流程。 [根 POM](../../pom.xml) · [GitHub Actions](../../.github/workflows/main.yml)

| 一级聚合器 | 子模块路径和职责 | POM |
| --- | --- | --- |
| `core` | `model` 提供 RDF/数据库项、类型、IQ（Intermediate Query）树和工厂。`obda` 提供本体、映射和 OBDA 规格抽象。`optimization` 提供 IQ 优化器、lens 展开与 planner。`kg-query` 提供 `KGQuery`、RDF4J 查询翻译和结果接口。 | [core](../../core/pom.xml) · [kg-query](../../core/kg-query/pom.xml) |
| `ontology` | `owlapi` 将 OWLAPI 对象转换并分类为 Ontop 的 OWL 2 QL 本体模型。 | [ontology](../../ontology/pom.xml) · [owlapi](../../ontology/owlapi/pom.xml) |
| `db` | `rdb` 提供 JDBC 元数据、约束和 lens、关系代数解析、数据库方言绑定及 SQL 序列化。 | [db](../../db/pom.xml) · [rdb](../../db/rdb/pom.xml) |
| `mapping` | `core` 提取和变换映射、归并事实并处理 SPARQL 规则。`owlapi` 加载本体和事实。`sql/{core,native,r2rml,all,owlapi}` 分别负责 SQL 映射表示与转换、原生格式、R2RML、格式选择、与 OWLAPI 的组合及 Direct Mapping。 | [mapping](../../mapping/pom.xml) · [mapping/sql](../../mapping/sql/pom.xml) · [sql/all](../../mapping/sql/all/pom.xml) |
| `engine` | `reformulation/{core,sql}` 提供从查询到可执行 IQ 的流水线及 SQL 生成。`system/{core,owlapi,sql/core,sql/owlapi}` 提供引擎和 statement 接口、OWLAPI 配置、JDBC 执行和连接池、完整 SQL+OWLAPI 配置。 | [engine](../../engine/pom.xml) · [reformulation](../../engine/reformulation/pom.xml) · [system](../../engine/system/pom.xml) · [system/sql](../../engine/system/sql/pom.xml) |
| `binding` | `rdf4j` 提供虚拟 Repository、RDF4J 查询与结果适配、物化及预定义查询。`owlapi` 提供 OWLReasoner、连接和 statement 适配。 | [binding](../../binding/pom.xml) · [rdf4j](../../binding/rdf4j/pom.xml) · [owlapi](../../binding/owlapi/pom.xml) |
| `client` | `endpoint-core` 通过 RDF4J Repository 执行 SPARQL，做 HTTP 结果协商。`endpoint` 提供 Spring Boot HTTP 应用。`cli` 提供 endpoint、query、bootstrap、materialize 等命令入口。 | [client](../../client/pom.xml) · [endpoint](../../client/endpoint/pom.xml) · [cli](../../client/cli/pom.xml) |
| `test` | `lightweight-tests` 和 `docker-tests` 覆盖多数据库。`rdb2rdf-compliance` 与 `sparql-compliance` 覆盖标准用例。`semantic-index` 提供用于测试和 Protégé 的 RDF 加载/语义索引能力。 | [test](../../test/pom.xml) · [semantic-index](../../test/semantic-index/pom.xml) |
| `protege` | `dependencies` 提供插件所需依赖包，`plugin` 实现 Protégé 扩展，`distribution` 将插件打入 Protégé 分发。插件提供自己的 JDBC pool 适配。 | [protege](../../protege/pom.xml) · [plugin](../../protege/plugin/pom.xml) · [ConnectionGenerator](../../protege/plugin/src/main/java/it/unibz/inf/ontop/answering/connection/pool/impl/ConnectionGenerator.java) |
| `build` | `distribution` 以 CLI 为基础打包分发，并带入运行时绑定。 | [build](../../build/pom.xml) · [distribution](../../build/distribution/pom.xml) |

核心依赖从客户入口指向查询引擎和底层表示。图中箭头表示当前 POM 的主要依赖方向，省略测试作用域及重复的底层直接边。RDF4J 的生产依赖经过 `system/core` 和 `reformulation/core`，运行时由调用方提供 SQL 配置。SQL 后端测试依赖在 RDF4J 模块里显式声明。 [RDF4J POM](../../binding/rdf4j/pom.xml) · [system/sql/core POM](../../engine/system/sql/core/pom.xml) · [system/sql/owlapi POM](../../engine/system/sql/owlapi/pom.xml)

```mermaid
flowchart TD
    cli["client/cli"] --> ep["client/endpoint"]
    ep --> epcore["client/endpoint-core"]
    epcore --> rdf4j["binding/rdf4j"]
    ep --> sqlowl["engine/system/sql/owlapi"]
    owlapi["binding/owlapi"] --> sys["engine/system/core"]
    rdf4j --> sys
    sqlowl --> sqlsys["engine/system/sql/core"]
    sqlsys --> sys
    sqlsys --> sqlref["engine/reformulation/sql"]
    sqlsys --> sqlmap["mapping/sql/all"]
    sqlref --> ref["engine/reformulation/core"]
    sys --> ref
    ref --> kg["core/kg-query"]
    sqlmap --> mapcore["mapping/sql/core"]
    mapcore --> mapping["mapping/core"]
    mapping --> kg
    mapcore --> db["db/rdb"]
    sqlref --> db
    kg --> obda["core/obda"]
    kg --> opt["core/optimization"]
    opt --> model["core/model"]
    obda --> model
    db --> obda
```

## 查询处理

1. Spring Endpoint 由 `OntopVirtualRepositoryBean` 用 `OntopSQLOWLAPIConfiguration` 装配本体、原生 OBDA 或 R2RML 映射、约束、lens、事实、规则和 JDBC 配置。Repository 初始化时加载 `OBDASpecification` 和查询引擎，引擎将规格传给 `ReformulationFactory`，再用 `OntopSystemFactory` 创建 `DBConnector`。 [Endpoint 装配](../../client/endpoint/src/main/java/it/unibz/inf/ontop/endpoint/beans/OntopVirtualRepositoryBean.java#L31) · [Repository 初始化](../../binding/rdf4j/src/main/java/it/unibz/inf/ontop/rdf4j/repository/impl/OntopVirtualRepository.java#L66) · [OntopSystemConfiguration](../../engine/system/core/src/main/java/it/unibz/inf/ontop/injection/OntopSystemConfiguration.java#L17) · [OntopQueryEngineImpl](../../engine/system/core/src/main/java/it/unibz/inf/ontop/answering/impl/OntopQueryEngineImpl.java#L23)
2. `SparqlQueryController` 接收 `/sparql`，`SparqlQueryExecutor` 取得 Repository connection 并调用 `prepareQuery`，根据 Tuple、Boolean、Graph 结果选择响应格式。Repository 用 RDF4J 解析 SPARQL，`OntopTupleQuery`／`OntopBooleanQuery` 把解析树和 `BindingSet` 交给 `RDF4JQueryFactory`，再执行对应 `KGQuery`。OWLAPI 入口也委托给系统层的 `OntopStatement`。 [Controller](../../client/endpoint/src/main/java/it/unibz/inf/ontop/endpoint/controllers/SparqlQueryController.java#L31) · [执行器](../../client/endpoint-core/src/main/java/it/unibz/inf/ontop/endpoint/processor/SparqlQueryExecutor.java#L46) · [SELECT](../../binding/rdf4j/src/main/java/it/unibz/inf/ontop/rdf4j/query/impl/OntopTupleQuery.java#L33) · [ASK](../../binding/rdf4j/src/main/java/it/unibz/inf/ontop/rdf4j/query/impl/OntopBooleanQuery.java#L30) · [OWLAPI statement](../../binding/owlapi/src/main/java/it/unibz/inf/ontop/owlapi/connection/impl/DefaultOntopOWLStatement.java)
3. `RDF4JQueryTranslatorImpl` 将传入的 IRI 和字面量转成 IQ 常量。ASK 使用零投影变量的 IQ。`QuestStatement` 按查询类型分派，`QuestQueryProcessor` 以查询、`QueryContext` 和 `forNativeConsumption` 查可执行 IQ 缓存。缓存未命中时依次执行 SPARQL→IQ、TBox 重写、图模式简化、饱和映射展开、结构与语义优化、planner、SQL 生成。缓存保存查询计划。RDF4J 查询对象的相等性包含查询原文和绑定集。 [翻译器](../../core/kg-query/src/main/java/it/unibz/inf/ontop/query/translation/impl/RDF4JQueryTranslatorImpl.java#L93) · [查询分派](../../engine/system/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/QuestStatement.java#L219) · [改写流水线](../../engine/reformulation/core/src/main/java/it/unibz/inf/ontop/answering/reformulation/impl/QuestQueryProcessor.java#L79) · [缓存键](../../engine/reformulation/core/src/main/java/it/unibz/inf/ontop/answering/reformulation/impl/GuiceBasedQueryCache.java#L22) · [绑定集相等性](../../core/kg-query/src/main/java/it/unibz/inf/ontop/query/impl/RDF4JKGQueryImpl.java#L42)
4. `SQLGeneratorImpl` 生成顶层 `ConstructionNode` 与底层 `NativeNode`。 `SQLQuestStatement` 通过 JDBC 执行 `NativeNode` 的 SQL。SELECT 用 SQL 类型、投影和构造节点重建 RDF 项，ASK 用结果是否存在得到布尔值。空 IQ 可直接产生空结果或 `false`。保留这层转换可维持 IRI 模板、类型化字面量、未绑定变量和查询后处理语义。 [SQL 生成](../../engine/reformulation/sql/src/main/java/it/unibz/inf/ontop/answering/reformulation/generation/impl/SQLGeneratorImpl.java#L134) · [SQL 执行](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/SQLQuestStatement.java#L164) · [结果转换](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/query/resultset/impl/JDBCTupleResultSet.java#L60)

`OntopVirtualRepository.isWritable()` 返回 `false`，其 connection 的 `prepareUpdate` 拒绝写入。`KGQueryFactory.createInsertQuery` 的现有用法是将配置内的 SPARQL INSERT 规则翻译成 IQ，再并入虚拟映射。`SemanticIndexRepository` 也有 JDBC INSERT，服务于 RDF 数据加载到语义索引的路径。业务 DML 需要独立入口。 [Repository](../../binding/rdf4j/src/main/java/it/unibz/inf/ontop/rdf4j/repository/impl/OntopVirtualRepository.java#L93) · [prepareUpdate](../../binding/rdf4j/src/main/java/it/unibz/inf/ontop/rdf4j/repository/impl/OntopRepositoryConnectionImpl.java#L448) · [RuleExtractorImpl](../../mapping/core/src/main/java/it/unibz/inf/ontop/spec/rule/impl/RuleExtractorImpl.java#L88) · [DefaultMappingTransformer](../../mapping/core/src/main/java/it/unibz/inf/ontop/spec/mapping/transformer/impl/DefaultMappingTransformer.java#L87) · [SemanticIndexRepository](../../test/semantic-index/src/main/java/it/unibz/inf/ontop/si/repository/impl/SemanticIndexRepository.java#L267)

## 数据库到 RDF 的映射

- 原生 `.obda` 的 `mappingId`、`source`、`target` 由 `OntopNativeMappingParser` 解析。R2RML 的逻辑表和 term map 经 `R2RMLMappingParser` 与 `R2RMLToSQLPPTriplesMapConverter` 转换。两条路径汇合成 `SQLPPMapping`／`SQLPPTriplesMap`，每个 triples map 带源 SQL 和目标 RDF atoms。 [原生解析器](../../mapping/sql/native/src/main/java/it/unibz/inf/ontop/spec/mapping/parser/impl/OntopNativeMappingParser.java) · [R2RML 解析器](../../mapping/sql/r2rml/src/main/java/it/unibz/inf/ontop/spec/mapping/parser/impl/R2RMLMappingParser.java) · [R2RML 转换器](../../mapping/sql/r2rml/src/main/java/it/unibz/inf/ontop/spec/mapping/parser/impl/R2RMLToSQLPPTriplesMapConverter.java)
- `SQLMappingExtractor` 用 JDBC 或序列化的数据库元数据，可叠加 lens 与隐式约束。`SQLPPMappingConverterImpl` 解析源 SELECT 的关系代数，将投影变量绑定到目标模板，得到 `MappingAssertion` IQ。随后展开元映射、补类型和空值过滤，并验证本体与映射的一致性。复杂源 SELECT 可以在读取路径中作为黑盒视图处理。 [提取器](../../mapping/sql/core/src/main/java/it/unibz/inf/ontop/spec/mapping/impl/SQLMappingExtractor.java#L147) · [源到目标转换](../../mapping/sql/core/src/main/java/it/unibz/inf/ontop/spec/mapping/pp/impl/SQLPPMappingConverterImpl.java#L59) · [SELECT 解析](../../db/rdb/src/main/java/it/unibz/inf/ontop/spec/sqlparser/SelectQueryParser.java)
- `OWLAPITranslatorOWL2QL` 翻译并分类业务本体。`DefaultOBDASpecificationExtractor` 收集映射、事实、规则，交给 `DefaultMappingTransformer` 完成事实并入、等价处理、TBox 饱和、规则应用和归一化。最终 `OBDASpecification` 提供 `SaturatedTBox`、`SaturatedMapping`、`DBParameters`，供重写和查询展开使用。 [OWL 2 QL 翻译](../../ontology/owlapi/src/main/java/it/unibz/inf/ontop/spec/ontology/owlapi/OWLAPITranslatorOWL2QL.java#L68) · [规格提取](../../mapping/core/src/main/java/it/unibz/inf/ontop/spec/impl/DefaultOBDASpecificationExtractor.java#L45) · [规格构造](../../mapping/core/src/main/java/it/unibz/inf/ontop/spec/mapping/transformer/impl/DefaultMappingTransformer.java#L87) · [规格接口](../../core/obda/src/main/java/it/unibz/inf/ontop/spec/OBDASpecification.java)
- 映射中的连接、投影、IRI 模板、推理和黑盒视图可以把多种关系状态映成同一 RDF 表述。Action 用 SPARQL 获取业务对象对应的显式键和版本，再使用独立 SQL 契约。元映射展开可在加载时查库枚举谓词或类，写入改变这些枚举时需要重新构建规格。 [元映射展开](../../mapping/sql/core/src/main/java/it/unibz/inf/ontop/spec/mapping/pp/impl/MetaMappingExpanderImpl.java)

## JDBC 连接与事务边界

| 路径 | 源码行为与 Action 影响 | 源码 |
| --- | --- | --- |
| 元数据与常驻连接 | 映射装载使用 `LocalJDBCConnectionUtils` 直连或延迟连接，按提取范围关闭。`JDBCConnector.connect()` 可另持一个连接以保持 H2 等库存活。两者都有各自生命周期。 | [元数据连接](../../mapping/sql/core/src/main/java/it/unibz/inf/ontop/spec/mapping/impl/SQLMappingExtractor.java#L194) · [常驻连接](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/JDBCConnector.java#L59) |
| 请求连接与池 | `JDBCConnector.getConnection()` 从 `JDBCConnectionPool` 取 JDBC connection，包装为 `SQLConnection`。默认池为 Tomcat，另有 Hikari 和 Dummy。现有 Hikari 实现固定设置 `readOnly=true`。关闭包装层会关闭/归还底层连接，关闭 connector 负责关闭池。 | [JDBCConnector](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/JDBCConnector.java#L81) · [默认配置](../../engine/system/sql/core/src/main/resources/it/unibz/inf/ontop/injection/system-sql-default.properties) · [Hikari](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/pool/impl/HikariConnectionPool.java#L21) |
| `SQLConnection` | 将 `commit`、`rollBack`、`setAutoCommit` 委托给 JDBC。如果建语句时发现连接已关闭，会重新借连接。Action 事务必须固定一个连接，失联时终止该事务。 | [SQLConnection](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/SQLConnection.java#L57) · [OBDAConnection](../../engine/system/core/src/main/java/it/unibz/inf/ontop/answering/connection/OBDAConnection.java#L34) |
| RDF4J 事务方法 | `begin()` 只标记 `isActive`，`begin(IsolationLevel)` 为空实现，`getIsolationLevel()` 返回 `NONE`。Action 由 JDBC 显式设置事务状态和隔离级别。 | [RDF4J connection](../../binding/rdf4j/src/main/java/it/unibz/inf/ontop/rdf4j/repository/impl/OntopRepositoryConnectionImpl.java#L558) |
| PostgreSQL statement | 由驱动属性选择的 `PostgresJDBCStatementInitializer` 在 fetch size 大于零时关闭 autocommit，并在关闭 statement 时发出 `COMMIT`。默认 fetch size 是 500。Action 的结果和语句关闭路径必须与此终结器隔离。 | [Postgres initializer](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/PostgresJDBCStatementInitializer.java#L18) · [默认配置](../../engine/system/sql/core/src/main/resources/it/unibz/inf/ontop/injection/system-sql-default.properties#L14) |
| 执行线程与结果集 | `QuestStatement.execute(KGQuery)` 启动工作线程并等待 latch，其中断分支未继续等待。SQL 结果集可通过回调关闭 statement。Action 适配器走同步的可执行 IQ 入口，显式管理语句和结果集的关闭。 | [执行线程](../../engine/system/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/QuestStatement.java#L244) · [SELECT 关闭回调](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/answering/connection/impl/SQLQuestStatement.java#L182) · [ASK 关闭回调](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/query/resultset/impl/SQLBooleanResultSet.java#L45) |

## 扩展点

- `OntopModelConfigurationImpl.getInjector()` 由各层 Configuration 组合 Guice modules。`OntopAbstractModule` 从 settings 解析接口对应的实现类并用 `FactoryModuleBuilder` 创建 assisted factory。SQL 模块以此装配 pool 与 initializer，方言 settings 按 JDBC driver 选取元数据、SQL 序列化及类型实现。这些能力适合复用现有查询配置并增加独立的 Action 装配。 [Guice 装配](../../core/model/src/main/java/it/unibz/inf/ontop/injection/impl/OntopModelConfigurationImpl.java#L59) · [工厂绑定](../../core/model/src/main/java/it/unibz/inf/ontop/injection/impl/OntopAbstractModule.java#L38) · [SQL module](../../engine/system/sql/core/src/main/java/it/unibz/inf/ontop/injection/impl/OntopSystemSQLModule.java#L17) · [方言默认配置](../../db/rdb/src/main/resources/it/unibz/inf/ontop/injection/sql-default.properties)
- `OntopSQLOWLAPIConfiguration.loadQueryReformulator()` 经现有 builder/工厂加载 OBDA 规格，能直接获得 `QueryReformulator` 供 Action 的读适配器使用。`RDF4JQueryFactory` 接收解析树和外部绑定，适合静态查询模板。`OntopRDF4JPredefinedQueryEngineImpl` 可供参考其注册和参数校验思路，它的参考 IQ 重写路径创建空 `QueryContext`，调用时的上下文在另一处用于 query logger。Action 查询采用显式传入的可信身份上下文。 [加载改写器](../../engine/reformulation/core/src/main/java/it/unibz/inf/ontop/injection/impl/OntopReformulationConfigurationImpl.java#L83) · [RDF4JQueryFactory](../../core/kg-query/src/main/java/it/unibz/inf/ontop/query/RDF4JQueryFactory.java) · [预定义查询](../../binding/rdf4j/src/main/java/it/unibz/inf/ontop/rdf4j/predefined/impl/OntopRDF4JPredefinedQueryEngineImpl.java#L279)
- `QueryContextImpl` 在开启 `ontop.authorization` 时从归一化 header 提取用户、角色和组。优化层可据此求值映射中的权限函数。Action 对已认证主体实施独立的写授权，将服务端验证过的身份投影到该上下文，防止调用者用请求 header 冒充租户或角色。 [QueryContextImpl](../../core/model/src/main/java/it/unibz/inf/ontop/evaluator/impl/QueryContextImpl.java#L50) · [权限函数求值器](../../core/optimization/src/main/java/it/unibz/inf/ontop/iq/optimizer/impl/AuthorizationFunctionEvaluatorImpl.java)
