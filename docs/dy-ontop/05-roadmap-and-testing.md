# 分阶段实施与测试

以下为分阶段实施顺序。源码基线和后续同连接查询入口的验证分别记录在[源码基线检查](#源码基线检查)和[事务边界](06-action-transaction-boundary.md)。

## 阶段与验收标准

| 阶段 | 工作 | 退出条件 |
| --- | --- | --- |
| 0 · 源码分析与架构讨论 | 固定 `version5` 基线。核对 Maven 依赖、查询和映射链路、事务边界，完成 Action 模型和部署方案。 | 评审源码证据、订单审批示例、写入范围与兼容性约束。 |
| 1 · 模型与查询事务验证 | 引入可选 Maven 模块、Action RDF/YAML 解析和发布校验。实现同连接读适配，用真实 PostgreSQL 验证类型化 SELECT/ASK、游标关闭和回滚边界。先用测试 fixture 验证，随后接入业务写入。 | 绑定结果和标准 Ontop 路径一致。PostgreSQL 在 fetch size 大于零时关闭结果仍保持事务。模拟连接断开时没有重借连接或继续执行。 |
| 2 · 订单审批纵向闭环 | 实现 Java `ActionService` 和单对象 UPDATE，提供角色与对象授权、ASK、行版本保护、审计、幂等与结果核对。 | 审批成功后普通 SPARQL 可读到更新。并发、失败、回滚和同键重放的结果与文档契约一致。 |
| 3 · 完成首版写入能力 | 增加创建、删除和单目标多步动作，提供可选 HTTP 应用与历史检索。发布 PostgreSQL 迁移、数据源和策略配置示例。 | 端到端覆盖 INSERT、UPDATE、DELETE，以及后一条 DML 失败后的全量回滚和审计完整性。Action 可选应用与现有查询部署并存。 |
| 4 · 部署验证与兼容性 | 正常 Ontop 发行包与 Action 发行包分别验证。运行恢复、权限、超时和池耗尽测试，确定审计和幂等保留策略。 | 基线 OBDA 回归通过，故障演练可以核对每个待确认执行，动作发布与停用对现有读入口的行为符合兼容性约束。 |

## 测试矩阵

| 层次 | 核心场景 | 验收断言 |
| --- | --- | --- |
| 定义／映射单元测试 | 重复 Action 键、未知类或策略、缺失映射、错误 RDF datatype／YAML schema 版本、错误 SELECT/ASK 类型、缺少目标锚点、变量遮蔽、SQL 操作或槽不符、非法 SQL 子集 | 拒绝装载整份无效发布，错误指向定义、模板或步骤，已启用计划均经过完整校验。 |
| 值转换与绑定 | 空结果、双行、必填未绑定、可选缺失、IRI、长整型范围、十进制精度、时区、SQL 和 SPARQL 特殊符号、伪造保留变量 | 行数判断严格，类型错误在业务 DML 前终止。特殊符号按值处理，SQL 结构与目标范围由已发布模板决定。 |
| H2 集成辅助 | 沿用轻量读 fixture 验证 RDF term、ASK 布尔结果、基本 JDBC 生命周期和 Java API 调用 | 可本地快速复现。PostgreSQL 的事务、版本冲突和 JDBC 行数语义由独立实库测试裁决。 |
| PostgreSQL 事务与资源 | SELECT/ASK、业务 PreparedStatement、成功审计在同一个 JDBC connection。验证关闭读取语句（正 fetch size）、查询中断、连接失效、提交后清理失败、池复用 | 可用 `pg_backend_pid()` 配合事务内可见性或连接追踪确认连接身份。第二连接在 commit 前读取不到未提交数据，rollback 后仍为旧值。连接丢失后无自动重连。池复用时事务状态干净。 |
| PostgreSQL DML 与业务规则 | INSERT/UPDATE/DELETE 的成功路径、ASK false、语义规则错误、数据库约束错误、步骤后半段失败、审计写失败、影响行数超限 | 只在成功提交后改变原有 SPARQL 入口读到的对象。失败回滚全部业务变更，成功和失败事件符合各自事务契约。 |
| PostgreSQL 并发与幂等 | 两请求用相同旧版本、外部写入者在 ASK 后改状态、双请求创建同一键、同键同摘要并发及重放、同键异摘要、丢失提交应答后核对、受理后进程退出 | 用屏障让竞争时序可控。行版本与约束阻止重复效果。同键只有一次执行资格。连接和进程故障覆盖真实已提交、明确回滚及仍未知三种结果。核对后只保留一个成功结果。 |
| 治理和 API | 无角色、跨租户目标、伪造身份 header、撤权后重放、历史越权、退役版本查询、日志脱敏、认证后规则超时 | 拒绝范围正确、历史访问使用当前授权，失败响应不泄露目标存在性或 SQL 细节。审计能关联调用、规则、步骤与结果。 |
| Ontop 回归 | 默认 reactor、RDF4J/OWLAPI、现有 CLI/Endpoint，SELECT/ASK/CONSTRUCT/DESCRIBE，原生映射/R2RML、外部绑定、lens、合规测试、SPARQL Update 只读行为 | 旧调用入口的查询、返回类型、配置与打包兼容。禁用 Action 时无需 Action 配置、凭据或迁移。 |

数据库集成测试使用隔离的 schema、显式 fixture 和两条独立连接。并发用例用屏障固定 SELECT／ASK／DML 的顺序。故障注入以受控 data source 或 JDBC 包装器模拟异常，并用真实数据库复核结果。对提交应答丢失的两种分支，分别模拟数据库已 commit 后驱动抛错，以及提交前连接断开。验收从正常 Action 入口调用，并从正常 Ontop 查询入口核对数据。

## 现有测试入口与将来的 CI

现有 `binding/rdf4j` 有初始绑定测试，`mapping/sql/all` 有原生映射测试。合规用例位于 `test/sparql-compliance` 和 `test/rdb2rdf-compliance`。默认 CI 使用 Maven Wrapper，其 PostgreSQL 任务显式启动 compose 的 `pgsql` 服务并以 `pgsqllighttests` tag 跑轻量测试，轻量模块和 Docker 测试模块缺省跳过。 [RDF4JBindingsTest](../../binding/rdf4j/src/test/java/it/unibz/inf/ontop/rdf4j/repository/RDF4JBindingsTest.java) · [NativeMappingParserTest](../../mapping/sql/all/src/test/java/it/unibz/inf/ontop/spec/mapping/parser/NativeMappingParserTest.java) · [合规测试聚合](../../test/pom.xml) · [PG CI](../../.github/workflows/main.yml#L235) · [默认跳过配置](../../test/lightweight-tests/pom.xml#L15) · [Docker 测试配置](../../test/docker-tests/pom.xml#L15)

```sh
./mvnw -B -pl binding/rdf4j,binding/owlapi,mapping/sql/all,client/cli,test/sparql-compliance,test/rdb2rdf-compliance -am test
```

Action 的 CI 先用可选 `dy-ontop` profile 跑模块单测。实库验收将新增可选 `dy-ontop-postgres` profile，在独立 PostgreSQL 实例运行集成测试。以下命令在模块与 profile 落地后适用。

```sh
./mvnw -B -Pdy-ontop -pl action/http -am test
./mvnw -B -Pdy-ontop,dy-ontop-postgres -pl action/http -am verify
```

## 源码基线检查

在基线代码上用 JDK 11 和仓库 Maven Wrapper 运行了两组针对性测试。`NativeMappingParserTest` 通过 21 项，`RDF4JBindingsTest` 通过 6 项。验证程序还从文档读取订单示例，通过 RDF4J 和 Ontop 执行 SELECT/ASK，用 JSqlParser 核对 DML 参数槽，并用 H2 检查示例 SQL 的行数、回滚、提交后的可见性和旧版本保护。Action 事务协调器及其完整端到端回归列入后续阶段的验收。

```sh
./mvnw -B -ntp -pl binding/rdf4j,mapping/sql/all -am \
  -Dtest=RDF4JBindingsTest,NativeMappingParserTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

## 架构评审议题

| 议题 | 当前提案 |
| --- | --- |
| 首个业务域和数据库 | 订单审批作为贯穿样例。生产首版基于 PostgreSQL 主库，H2 用于开发快测。 |
| 发布与配置 | Turtle 定义与 YAML 写映射由部署方共同版本化。v1 通过重启切换。评审自有 RDF 命名空间、未来多版本共存与兼容策略。 |
| 原子性边界 | 业务和成功审计同库提交。对提交结果未知及独立失败审计的恢复采用持久受理记录。评审审计保留期、去重窗口及故障转移的持久性保证。 |
| 身份与规则 | 对象级授权基于租户和数据库内可保护的状态。评审对接的身份源、真实领域的角色与跨对象约束。 |
| 集成方式 | Java 服务先行，随后提供可选的独立 HTTP 应用。评审是否在后续版本提供与现有 Endpoint 共进程部署。 |
