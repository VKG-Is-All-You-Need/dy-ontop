# Dynamic Ontop CLI 与 DuckDB 订单示例

## 构建和启动

在仓库根目录用 JDK 11 或 17 构建 Dynamic Ontop CLI。压缩包包含 DuckDB JDBC 驱动、订单样例和 PostgreSQL Action 服务。也可从 GitHub Actions 的 `cli-demo` 成功运行下载 `dyontop-cli` 工件。 [构建配置](../../build/distribution/pom.xml) · [CI 配置](../../.github/workflows/dy-ontop.yml)

```sh
./mvnw -B -ntp -Pdy-ontop -pl build/distribution -am -DskipTests package
unzip build/distribution/target/dyontop-5.6.0-SNAPSHOT.zip -d dyontop-dist
cd dyontop-dist
./dyontop demo --host 127.0.0.1 --port 8091
```

Windows 使用 `dyontop.bat`。启动后可在 `http://127.0.0.1:8091/` 打开 SPARQL 工作台，在 Orders 分类里运行订单列表和审批状态检查。`./dyontop --help` 列出命令，`./dyontop demo --help` 列出示例参数。在示例中追加 `--db-file ./orders.duckdb` 可使用本地数据库文件。默认使用内存数据库。初始化脚本保留已有的同键订单。 [DuckDB 配置](../../action/examples/orders-duckdb/orders.properties) · [预置查询](../../action/examples/orders-duckdb/orders.toml)

使用 HTTP 验证 ASK 的返回值为 `true`。

```sh
curl -fsSG http://127.0.0.1:8091/sparql \
  --data-urlencode 'query=ASK { <https://example.org/orders/instance/north/42> <https://example.org/orders/status> "PENDING" }' \
  -H 'Accept: application/sparql-results+json'
```

## 加载自己的本体和映射

`endpoint` 接受 Ontop 的 `.obda` 或 R2RML 映射和 JDBC properties。以下命令显式加载同一个示例，也可以用 `--db-url` 和 `--db-driver` 覆盖连接设置。 `query` 直接在终端执行 SPARQL SELECT。

```sh
EXAMPLE=examples/orders-duckdb
./dyontop endpoint --ontology "$EXAMPLE/orders.ttl" \
  --mapping "$EXAMPLE/orders.obda" --properties "$EXAMPLE/orders.properties" \
  --portal "$EXAMPLE/orders.toml" --host 127.0.0.1 --port 8091

./dyontop query --ontology "$EXAMPLE/orders.ttl" \
  --mapping "$EXAMPLE/orders.obda" --properties "$EXAMPLE/orders.properties" \
  --query "$EXAMPLE/orders.rq"
```

## 启动 Action、Agent 和自动化

DuckDB 示例运行虚拟知识图谱的 SPARQL 读路径。`action` 命令使用 PostgreSQL 执行版本保护、事务写回和审计。先安装订单表、Action 表与工作流表，再配置身份文件和环境变量。发行包中的 `action/examples/orders` 和 `action/runtime/src/main/resources` 对应部署指南中的样例路径。 [订单库与身份配置](08-dynamic-ontology-v1.md#安装与启动) · [工作流迁移](09-configured-workflows.md#安装和配置)

```sh
./dyontop action --config action/examples/orders/server.properties \
  --host 127.0.0.1 --port 8090 --workflows-file workflows.yaml --check

./dyontop action --config action/examples/orders/server.properties \
  --host 127.0.0.1 --port 8090 --workflows-file workflows.yaml
```

命令行选项优先于 `server.properties`。`--workflows-file workflows.yaml` 以配置文件所在目录为基准。`--check` 校验配置并退出。`--db-url`、`--db-user`、`--pool-size` 和 `--poll-interval-ms` 可覆盖对应的部署设置。数据库密码和 HMAC 密钥通过环境变量提供。
