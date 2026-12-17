# Dy-Ontop Studio

Studio 是 Dy-Ontop 的配置编辑与实时测试工作台。订单样例内置 DuckDB，启动后会运行一条真实的 Ontop SPARQL 查询。界面支持中英文。 [CLI 发行包](10-cli-and-duckdb.md)

![Dy-Ontop Studio 中的订单查询和实时执行轨迹](assets/studio-workspace.png)

## 启动

在 Dy-Ontop 发行包解压目录运行 `./dyontop studio`，然后打开 `http://127.0.0.1:8120/`。Windows 使用 `dyontop.bat studio`。追加 `--port 8121` 可改用其他本地端口。

从仓库构建时，使用 JDK 11 或 17。

```sh
./mvnw -B -ntp -Pdy-ontop -pl build/distribution -am -DskipTests package
unzip build/distribution/target/dyontop-5.6.0-SNAPSHOT.zip -d dyontop-dist
cd dyontop-dist
./dyontop studio
```

## 编辑与现场验证

左侧项目树支持编辑 OWL 本体、Ontop `.obda` 或 R2RML、JDBC properties、Action Turtle、YAML 写映射、Agent 与自动化规则、服务启动配置和 SPARQL。用顶部的 `导出 ZIP` 保存当前草稿，也可以通过项目树的 `＋` 重新打开 ZIP 或导入单文件。重新打开 ZIP 会恢复文件内容和映射格式。导出的部署配置可在解压后使用，按项目核对 `server.properties` 中的相对路径和身份文件。

- **SPARQL** 使用编辑器里的本体、映射、连接和查询执行 SELECT、ASK、CONSTRUCT 或 DESCRIBE。查询文本变化时会复用已编译的读映射。修改本体、映射或 JDBC 设置会重新编译。
- **查看 SQL** 显示 Ontop 生成的原生 SQL 和 RDF 结果构造步骤，只进行查询改写。
- **配置校验** 重新装配读映射和数据库元数据，检查 Action 的 RDF 定义、SQL 写映射和工作流引用。用 `dyontop action --check` 核对 PostgreSQL 中实际存在的写映射列及审计表。
- **执行控制台** 显示实时阶段、耗时条、错误信息、查询结果或 Action 回执。运行历史保存在当前页面会话。按 `Ctrl+Enter` 或 `⌘+Enter` 运行当前检查。

## 测试运行中的 Action

1. 按订单样例部署 PostgreSQL Action 服务并加载 `workflows.yaml`。Studio 默认连接本机 `8090`，可用 `./dyontop studio --action-port 8092` 指定另一端口。 [PostgreSQL 与工作流部署](09-configured-workflows.md)
2. 在 Action 栏填入 Bearer 令牌，点击 **加载 Action**。选择有权执行的动作，用类型化表单或原始 JSON 填写参数。整型和十进制的文本值会保留精度。
3. 运行 **预检 Action**，核对目标参数和行版本，再确认执行。参数变化后需要重新预检。提交时会在写事务里重新核验版本和 ASK，提交成功后显示执行 ID。
4. 如果提交结果待核对，使用 **重试本次提交**。当前会话会重发原参数、版本和幂等键。已经提交的执行会返回原回执。

要在 SPARQL 中看到写回结果，把 Studio 的读连接指向订单样例使用的同一个 PostgreSQL 库，并使用 `org.postgresql.Driver` 和相应的测试库连接信息。运行订单查询观察 `PENDING` 转为 `APPROVED`，同时检查版本增加。编辑写映射或自动化之后，导出草稿并用新的配置启动 Action 服务。 [评估与实库验证](12-product-review.md)
