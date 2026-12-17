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

左侧项目树支持编辑 OWL 本体、Ontop `.obda` 或 R2RML、JDBC properties、Action Turtle、YAML 写映射、Agent 与自动化规则、服务启动配置和 SPARQL。点击项目树上的 `＋` 导入文件，顶部的 `导出 ZIP` 下载当前草稿。导出的文件仍可用于 CLI 配置。不同项目的文件名可以在导出后按 `server.properties` 的路径设置整理。

- **SPARQL** 使用编辑器里的本体、映射、连接和查询执行 SELECT、ASK、CONSTRUCT 或 DESCRIBE。查询文本变化时会复用已编译的读映射。修改本体、映射或 JDBC 设置会重新编译。
- **配置校验** 重新装配读映射和数据库元数据，检查 Action 的 RDF 定义、SQL 写映射和工作流引用。连接写库并检查事务表时可使用 `dyontop action --check`。
- **执行控制台** 显示实时阶段、耗时、错误信息、查询结果或 Action 回执。运行历史保存在当前页面会话。按 `Ctrl+Enter` 或 `⌘+Enter` 运行当前检查。

## 测试运行中的 Action

先按订单样例部署 PostgreSQL Action 服务，加载 `workflows.yaml` 后启动，再在 Studio 的 Action 栏填写本体名、动作名和 Bearer 令牌。Studio 默认连接本机 `8090`，可用 `./dyontop studio --action-port 8092` 指定另一端口。 [PostgreSQL 与工作流部署](09-configured-workflows.md)

预检返回服务的验证结果。点击执行并确认后，服务按当前发布的 Action 配置执行事务。当前页面中的相同动作和参数会复用同一个幂等键。要让编辑中的写映射或自动化生效，导出草稿并用新的配置启动 Action 服务。
