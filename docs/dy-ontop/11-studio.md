# Dy-Ontop Studio

Studio 是 Dy-Ontop 的配置编辑与实时测试工作台。桌面发行包自带 Java、DuckDB 和示例专用 PostgreSQL，点开程序就会启动本地引擎并打开默认浏览器。界面支持中英文。 [桌面版下载](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases)

![Dy-Ontop Studio 中的订单查询和实时执行轨迹](assets/studio-workspace.png)

## 启动

在 GitHub Release 的 **Assets** 中选择适合系统的桌面包。

| 平台 | 打开方式 |
| --- | --- |
| Windows x64 | 双击 `windows-x64.msi` 安装，再从开始菜单打开 **Dy-Ontop Studio**。也可以解压便携 ZIP，双击 `Dy-Ontop Studio.exe`。安装版可从系统设置的已安装应用中卸载。 |
| macOS | Apple 芯片选择 `macos-arm64.zip`，Intel 芯片选择 `macos-x64.zip`。解压并打开 `Dy-Ontop Studio.app`。 |
| Linux x64 | 解压 `linux-x64.tar.gz`，打开包内 `bin/Dy-Ontop Studio`。 |

关闭桌面启动窗口会退出本地引擎。便携版可以在退出后删除解压目录。桌面预览使用开发者自签或未签名发行包，Windows 或 macOS 可能在首次打开时要求系统确认。通过项目发布页提供的 SHA‑256 文件可校验下载。

## 试用内置示例

启动时先显示示例选择页。

![Studio 首次启动时的内置示例选择页](assets/studio-desktop-examples.png)

| 示例 | 可以试到的功能 |
| --- | --- |
| 审批一条订单 | 从 SPARQL 结果点订单 42，查看通过预检的审批建议，再核对并确认。刷新查询可以看到版本增加和状态变为 `APPROVED`。 |
| 看自动化执行 | 点击 **创建示例订单**。真实规则监听已提交的创建事件，自动审批订单 1001。控制台展示创建与审批的两个执行 ID。 |
| 查找低库存 | 查询库存本体，找出低于补货线的商品，并查看 Ontop 改写生成的 SQL。 |
| 浏览订单 | 用内置 DuckDB 数据练习 SELECT 和 ASK。 |

订单写回和规则示例使用独立的临时 PostgreSQL 库。退出软件后清理该示例库。示例令牌和数据库密码留在本地进程内。

## 连接自己的数据库

打开 **数据库驱动**。DuckDB 和 PostgreSQL 驱动已内置。H2、MySQL、MariaDB、SQL Server 和 SQLite 可以点击 **安装**，Studio 从 Maven Central 下载固定版本、校验 SHA‑256，并在当前会话启用。联网失败时，工作台会显示下载状态和网络提示。

点击 **使用** 后，填写数据库主机、数据库名和所需账号，Studio 会生成连接 URL。文件型数据库填写数据库文件，特殊连接选项可在 **高级 JDBC URL** 里调整。工作区保存连接配置，映射和本体仍可在文件面板编辑或导入。

## 命令行与已有工作区

命令行发行包可用 `./dyontop studio`，然后打开 `http://127.0.0.1:8120/`。Windows 使用 `dyontop.bat studio`。追加 `--port 8121` 可改用其他本地端口。 [CLI 发行包](10-cli-and-duckdb.md)

团队可以共用导出的工作区。启动时用 `--workspace` 加载 ZIP，Studio 会直接运行其中的 SPARQL。令牌可由启动环境提供，浏览器只接收是否已配置的标记。以下命令使用已部署的本地 Action 服务和现有的 `ACTION_TOKEN`。

```sh
DYONTOP_STUDIO_ACTION_TOKEN="$ACTION_TOKEN" ./dyontop studio --workspace order-project.zip
```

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

## 从查询结果找到适用的 Action

![Studio 从订单对象生成审批建议，填入大整数订单键、默认备注并显示已预检的行版本](assets/studio-object-suggestions.png)

1. 按订单样例部署 PostgreSQL Action 服务并加载 `workflows.yaml`。Studio 默认连接本机 `8090`，可用 `./dyontop studio --action-port 8092` 指定另一端口。 [PostgreSQL 与工作流部署](09-configured-workflows.md)
2. 运行包含对象 IRI 的 SELECT，例如样例中的 `?order`。点击结果里的 IRI，Studio 会依据当前身份、目标类型和实时 ASK 整理建议。如果启动时已配置令牌，点击后会自动检查。
3. 选择一项通过预检的建议。Studio 带出对象键和已发布的参数默认值，显示已预检的行版本。还有必填参数时，表单会聚焦到待补的输入。对未通过前置条件的 Action，建议卡片会显示原因。
4. 核对并确认后，服务再次核验目标、输入、版本和 ASK，事务提交后显示执行 ID。点击 **刷新查询结果** 可读取更新后的数据。如果结果待核对，使用 **重试本次提交** 取回原回执。

要在 SPARQL 中看到写回结果，把 Studio 的读连接指向订单样例使用的同一个 PostgreSQL 库，并使用 `org.postgresql.Driver` 和相应的测试库连接信息。将该工作区保存为 ZIP，后续可直接载入。运行订单查询观察 `PENDING` 转为 `APPROVED`，同时检查版本增加。

也可以从 Action 栏加载发布目录，或手动使用类型化表单和原始 JSON。编辑建议中的值后重新预检，整型键和十进制值保留精度。编辑写映射或自动化之后，用导出的配置启动 Action 服务。 [产品对比与实库验证](12-product-review.md)
