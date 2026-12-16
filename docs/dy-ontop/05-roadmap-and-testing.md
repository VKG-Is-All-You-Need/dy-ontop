# 分阶段实施与测试

以下记录首版的实施顺序与验收方法。 [源码基线检查](#源码基线检查) · [事务边界](06-action-transaction-boundary.md) · [动态本体验收](#动态本体验收)

## 阶段与验收标准

| 阶段 | 工作 | 退出条件 |
| --- | --- | --- |
| 0 · 源码分析与架构讨论 | 固定 `version5` 基线。核对 Maven 依赖、查询和映射链路、事务边界，完成 Action 模型和部署方案。 | 评审源码证据、订单审批示例、写入范围与兼容性约束。 |
| 1 · 模型与查询事务验证 | 引入可选 Maven 模块、Action RDF/YAML 解析和发布校验。实现同连接读适配，用真实 PostgreSQL 验证类型化 SELECT/ASK、游标关闭和回滚边界。先用测试 fixture 验证，随后接入业务写入。 | 绑定结果和标准 Ontop 路径一致。PostgreSQL 在 fetch size 大于零时关闭结果仍保持事务。模拟连接断开时没有重借连接或继续执行。 |
| 2 · 订单审批纵向闭环 | Java `OrderApprovalAction` 已支持单订单 UPDATE、角色与租户校验、ASK、行版本保护、成功审计和原键重试。 | PostgreSQL 验证普通 SPARQL 可读取更新，以及并发冲突、失败回滚和同键重放。 [订单审批](07-order-approval.md) |
| 3 · 首版写入能力 | 支持创建、删除和单目标多步动作，提供可选 HTTP 应用与历史检索。随模块提供 PostgreSQL 迁移、数据源和策略示例。 | 实库端到端覆盖 INSERT、UPDATE、DELETE，以及后续 DML 失败后的全量回滚、审计和历史授权。 |
| 4 · 部署与兼容性验收 | 构建独立 Action JAR，设置 PostgreSQL 实库 CI，并在默认 profile 下运行原有入口与合规用例。 | 独立应用用受限数据库角色完成写回，锁等待超时后可用原键重试。原有 RDF4J、OWLAPI、CLI／Endpoint 和 SPARQL／R2RML 合规用例通过。 |

## 测试矩阵

| 层次 | 核心场景 | 验收断言 |
| --- | --- | --- |
| 定义／映射单元测试 | 重复 Action 键、未知类或策略、缺失映射、错误 RDF datatype／YAML schema 版本、错误 SELECT/ASK 类型、缺少目标锚点、变量遮蔽、SQL 操作或槽不符、非法 SQL 子集 | 拒绝装载整份无效发布，错误指向定义、模板或步骤，已启用计划均经过完整校验。 |
| 值转换与绑定 | 空结果、双行、必填未绑定、可选缺失、IRI、长整型范围、十进制精度、时区、SQL 和 SPARQL 特殊符号、伪造保留变量 | 行数判断严格，类型错误在业务 DML 前终止。特殊符号按值处理，SQL 结构与目标范围由已发布模板决定。 |
| H2 集成辅助 | 沿用轻量读 fixture 验证 RDF term、ASK 布尔结果、基本 JDBC 生命周期和 Java API 调用 | 可本地快速复现。PostgreSQL 的事务、版本冲突和 JDBC 行数语义由独立实库测试裁决。 |
| PostgreSQL 事务与资源 | SELECT/ASK、业务 PreparedStatement、成功审计在同一个 JDBC connection。验证关闭读取语句（正 fetch size）、查询中断、连接失效、提交后清理失败、池复用 | 可用 `pg_backend_pid()` 配合事务内可见性或连接追踪确认连接身份。第二连接在 commit 前读取不到未提交数据，rollback 后仍为旧值。连接丢失后无自动重连。池复用时事务状态干净。 |
| PostgreSQL DML 与业务规则 | INSERT/UPDATE/DELETE 的成功路径、ASK false、语义规则错误、数据库约束错误、步骤后半段失败、审计写失败、影响行数超限 | 只在成功提交后改变原有 SPARQL 入口读到的对象。失败回滚全部业务变更，成功和失败事件符合各自事务契约。 |
| PostgreSQL 并发与幂等 | 两请求用相同旧版本、外部写入者在 ASK 后改状态、创建或重用被占用的目标键、同键并发及重放、同键异摘要、丢失提交应答后核对 | 用屏障让竞争时序可控。行版本与约束阻止重复效果。模拟 JDBC 调用在实际提交前后断线，验证原键核对后只有一个成功收据。 |
| 治理和 API | 无角色、跨租户目标、伪造身份 header、撤权后重放、历史越权、退役版本查询、日志脱敏、认证后规则超时 | 拒绝范围正确、历史访问使用当前授权，失败响应不泄露目标存在性或 SQL 细节。审计能关联调用、规则、步骤与结果。 |
| Ontop 回归 | 默认 reactor、RDF4J/OWLAPI、现有 CLI/Endpoint，SELECT/ASK/CONSTRUCT/DESCRIBE，原生映射/R2RML、外部绑定、lens、合规测试、SPARQL Update 只读行为 | 旧调用入口的查询、返回类型、配置与打包兼容。禁用 Action 时无需 Action 配置、凭据或迁移。 |

数据库集成测试使用隔离的 schema、显式 fixture 和两条独立连接。并发用例用屏障固定 SELECT／ASK／DML 的顺序。故障注入以受控 data source 或 JDBC 包装器模拟异常，并用真实数据库复核结果。对提交应答丢失的两种分支，分别模拟数据库已 commit 后驱动抛错，以及提交前连接断开。验收从正常 Action 入口调用，并从正常 Ontop 查询入口核对数据。

## 现有测试入口

现有 `binding/rdf4j` 有初始绑定测试，`mapping/sql/all` 有原生映射测试。合规用例位于 `test/sparql-compliance` 和 `test/rdb2rdf-compliance`。默认 CI 使用 Maven Wrapper，其 PostgreSQL 任务显式启动 compose 的 `pgsql` 服务并以 `pgsqllighttests` tag 跑轻量测试，轻量模块和 Docker 测试模块缺省跳过。 [RDF4JBindingsTest](../../binding/rdf4j/src/test/java/it/unibz/inf/ontop/rdf4j/repository/RDF4JBindingsTest.java) · [NativeMappingParserTest](../../mapping/sql/all/src/test/java/it/unibz/inf/ontop/spec/mapping/parser/NativeMappingParserTest.java) · [合规测试聚合](../../test/pom.xml) · [PG CI](../../.github/workflows/main.yml#L235) · [默认跳过配置](../../test/lightweight-tests/pom.xml#L15) · [Docker 测试配置](../../test/docker-tests/pom.xml#L15)

```sh
./mvnw -B -pl binding/rdf4j,binding/owlapi,mapping/sql/all,client/cli,test/sparql-compliance,test/rdb2rdf-compliance -am test
```

## 动态本体验收

在空的隔离 PostgreSQL 库上运行以下测试和可执行 JAR 构建。测试创建并清理 `app`、`dy_action` 和查询测试所需的数据库对象。用户名默认为 `postgres`，可用 `ontop.test.postgresql.user` 覆盖。CI 用 PostgreSQL 14 运行同一套命令，包含 JDK 11 和 17。 [Action CI 配置](../../.github/workflows/dy-ontop.yml)

```sh
./mvnw -B -ntp -Pdy-ontop -pl action/http -am \
  -Dtest=ActionRegistryTest,DynamicActionPostgreSQLTest,OrderApprovalPostgreSQLTest,TransactionalQueryPostgreSQLTest,ActionHttpPostgreSQLTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dontop.test.postgresql.url=jdbc:postgresql://127.0.0.1:7777/dy_ontop_test \
  -Dontop.test.postgresql.password="$PG_TEST_PASSWORD" verify
```

JDK 11 和 PostgreSQL 14.25 上通过 22 项，其中 18 项使用真实数据库。覆盖同连接、审批并发冲突、两种断线提交结果、SQL 和审计失败回滚、多步 DML、RDF 绑定歧义、旧收据迁移、HTTP 身份及租户隔离。另用生成的 JAR 和受限数据库角色分别加载原生 OBDA 与 R2RML 读映射，验证启动、锁等待超时后的回滚与原键重试、CRUD、历史和日志脱敏。

关闭 Action profile 的兼容性回归通过 644 项，按现有套件配置跳过 105 项。覆盖 RDF4J、OWLAPI、CLI／Endpoint、原生读映射和 R2RML 转换、SPARQL 和 RDB2RDF 合规用例。CLI／Endpoint reactor 的默认打包也已通过。复现时可以从旧测试入口选择下列测试类。

```sh
./mvnw -B -ntp -pl binding/rdf4j,binding/owlapi,client/cli,test/sparql-compliance,test/rdb2rdf-compliance -am \
  -Dtest=RDF4JBindingsTest,OfflineOnlineMarriageTest,NativeMappingParserTest,SimpleMappingVirtualABoxTest,OntopEndpointTest,OntopEndpointNoPortalTest,OntopEndpointWithAccessControlInLensTest,OntopEndpointWithAccessControlInMappingTest,OntopOBDAToR2RMLTest,OntopR2RMLToOBDATest,OntopQueryTest,MemorySPARQLOntopQueryTest,MemorySPARQL11QueryTest,RDB2RDFTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

## 源码基线检查

在基线代码上用 JDK 11 和仓库 Maven Wrapper 运行了两组针对性测试。`NativeMappingParserTest` 通过 21 项，`RDF4JBindingsTest` 通过 6 项。初始设计阶段用 H2 检查了文档订单示例的 SELECT／ASK、DML 行数、回滚、提交可见性和旧版本保护。v1 的验收以上述 PostgreSQL 试验为准。

```sh
./mvnw -B -ntp -pl binding/rdf4j,mapping/sql/all -am \
  -Dtest=RDF4JBindingsTest,NativeMappingParserTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

## 架构评审议题

| 议题 | 当前提案 |
| --- | --- |
| 首个业务域和数据库 | 订单审批作为贯穿样例。生产首版基于 PostgreSQL 主库，H2 用于开发快测。 |
| 发布与配置 | 部署方共同版本化 Turtle 定义与 YAML 写映射。目录可以包含多个版本，重启时应用新发布。 |
| 原子性边界 | 业务和成功审计同库提交。未知结果由原键重试核对。审计保留期、去重窗口和故障转移持久性按部署确定。 |
| 身份与规则 | 对象级授权基于租户和数据库内可保护的状态。内置 HTTP 认证使用配置式 Bearer 主体。企业身份源和跨对象约束可独立评审。 |
| 集成方式 | Java 服务和可选独立 HTTP 应用共用运行时。 |
