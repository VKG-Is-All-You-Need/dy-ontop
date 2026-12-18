# Dy-Ontop Studio

Preview 8 支持在同一个桌面窗口中打开多个工作区，并把待办、本体配置和诊断等标签页拖到不同分屏。桌面发行包自带 Java、DuckDB JDBC 驱动和示例专用 PostgreSQL。 [桌面版下载](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases)

## 启动

在 GitHub Releases 中打开预览版的 **Assets**，选择对应的平台文件。

| 平台 | 打开方式 |
| --- | --- |
| Windows x64 | 打开 `windows-x64.msi` 安装，再从开始菜单启动 **Dy-Ontop Studio**。便携 ZIP 解压后可直接打开 `Dy-Ontop Studio.exe`。 |
| macOS | Apple 芯片选择 `macos-arm64.zip`，Intel 芯片选择 `macos-x64.zip`。解压并打开 `Dy-Ontop Studio.app`。 |
| Linux x64 | 解压 `linux-x64.tar.gz`，打开包内 `bin/Dy-Ontop Studio`。 |

可使用发布页提供的 SHA-256 文件校验下载。Windows 或 macOS 可能在首次打开时要求系统确认。退出 Studio 后可删除便携版的解压目录。

## 桌面工作区

1. 从 **文件 → 新建工作区** 接入一套数据库，或用 **打开工作区** 选择已有 ZIP。也可在启动时重复传入 `--workspace` 打开多个 ZIP。侧栏列出已打开或保存的工作区。
2. 选中工作区，再从侧栏打开 **业务待办**、**接入工作区** 或 **配置与调试**。这些页面以标签页打开，菜单和命令面板作用于当前选中的工作区。
3. 在标签栏内拖动可调整顺序。拖到另一分屏中间可合并标签组，拖到边缘可上下或左右拆分。拖动分隔条可调整区域大小。
4. 启用 **启动时恢复工作区、标签页和分屏** 后，重开软件会恢复布局。各工作区用自己的数据库连接、本体和已发布 Action，缺少本次会话凭据的工作区会显示重新连接入口。

`Ctrl+K` 或 `⌘K` 打开命令面板，`Ctrl+W` 或 `⌘W` 关闭当前标签。可从 **设置** 切换显示语言和待办筛选。 [新版双工作区演示](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.8/dy-ontop-studio-demo.mp4)

Studio 移植了 Orca 的标签组拆分树、空组收拢、标签跨组移动和区域判定规则，以 Swing 标签页和分屏承载 Dy-Ontop 的业务界面。上游采用 MIT 许可，软件包内保留其许可证。 [Orca 标签组源码](https://github.com/stablyai/orca/tree/7922f6f77b9e7f284f32427bffdbfb2ac43133ff/src/shared/workspace-layout/tab-groups) · [Orca 拖放区域源码](https://github.com/stablyai/orca/blob/7922f6f77b9e7f284f32427bffdbfb2ac43133ff/src/renderer/src/components/tab-group/drag/tab-drop-zone.ts)

## Windows 卸载

退出 Studio 后，在 **设置 → 应用 → 已安装的应用** 中找到 **Dy-Ontop Studio**，选择卸载。勾选 **同时清理本地数据** 会移除自动保存的工作区目录、标签页布局、偏好设置和已校验的 JDBC 缓存。此选项默认关闭。卸载会保留你自己的数据库和导出的工作区文件。

## 接入自己的业务数据

首次启动会进入 **业务待办**。点击 **项目配置** 或侧栏的 **接入工作区** 开始。一个业务工作区配置一个本体对象类型和一个作用于现有对象的已发布操作。

1. 填写读库的 JDBC URL、驱动、用户名和密码。DuckDB 和 PostgreSQL 驱动随桌面包提供。其他支持的 JDBC 读源可通过界面安装驱动。
2. 输入操作服务 URL 和会话令牌，点击 **加载已发布的操作**。远程服务使用 HTTPS，同机开发服务可以使用回环地址上的 HTTP。现场写入由服务端已发布的 PostgreSQL 参数化 SQL 写映射和调用者权限决定。 [PostgreSQL 与工作流部署](09-configured-workflows.md)
3. 加载已有的 OWL 本体与 Ontop OBDA 或 R2RML 映射，再点 **查找对象**。可通过 **导入 Studio ZIP** 或 **使用当前配置** 载入配置。还可以选中已发布的操作，从 **查找表** 选择带声明主键的表，再点 **生成表映射**。Studio 会带入操作的对象类和行 IRI 模板，并从 JDBC 元数据推断可唯一匹配的键和显示名称。需要手工指定时，在花括号中填写实际列名，并包含复合主键的每一列。
4. 点击 **打开业务工作区**。Studio 会记住上次使用的工作区。可通过 **打开已保存的工作区** 复用已有业务工作区 ZIP。保存的业务工作区 ZIP 不包含 JDBC 密码或操作令牌。重新打开时按需输入本次会话的凭据。

## 从业务待办执行操作

选择对象查看详情和操作状态。默认 **待办** 视图显示可处理或需要补充信息的对象，切换到 **全部对象** 可以查看本页未满足条件的对象。打开操作后，Studio 根据发布目录生成类型化表单。补充必填信息后，核对对象、参数和检查结果，再确认提交。服务在写入前复核权限和前置条件。提交完成后可查看回执及其执行 ID，并刷新查看更新后的对象。日常操作通过列表、详情和表单完成。

## 试用内置示例

从 **示例** 菜单或侧栏打开 **订单示例**，可选择订单、核对条件、确认审批并查看回执。同处提供 **库存** 和 **自动化** 示例。订单与自动化示例使用本机独立的临时 PostgreSQL 数据库。自动化由已提交的订单创建事件触发。 [内置订单示例视频](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.5/dy-ontop-studio-demo.mp4)

## 高级工作台

需要查看 SPARQL、Ontop 生成的 SQL 或工作区配置时，打开 **配置与调试**。使用自己的业务数据时，按部署指南配置 PostgreSQL Action 服务、调用者身份和权限。 [PostgreSQL 与工作流部署](09-configured-workflows.md)

## 可选的命令行 Web 工作台

开发人员可以从命令行打开独立的本地 Web 工作台。命令行发行包可用 `./dyontop studio`，然后打开 `http://127.0.0.1:8120/`。Windows 使用 `dyontop.bat studio`。追加 `--port 8121` 可改用其他本地端口。 [CLI 发行包](10-cli-and-duckdb.md)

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

### 编辑与现场验证

左侧项目树支持编辑 OWL 本体、Ontop `.obda` 或 R2RML、JDBC properties、Action Turtle、YAML 写映射、Agent 与自动化规则、服务启动配置和 SPARQL。用顶部的 `导出 ZIP` 保存当前草稿，也可以通过项目树的 `＋` 重新打开 ZIP 或导入单文件。重新打开 ZIP 会恢复文件内容和映射格式。导出的部署配置可在解压后使用，按项目核对 `server.properties` 中的相对路径和身份文件。

- **SPARQL** 使用编辑器里的本体、映射、连接和查询执行 SELECT、ASK、CONSTRUCT 或 DESCRIBE。查询文本变化时会复用已编译的读映射。修改本体、映射或 JDBC 设置会重新编译。
- **查看 SQL** 显示 Ontop 生成的原生 SQL 和 RDF 结果构造步骤，只进行查询改写。
- **配置校验** 重新装配读映射和数据库元数据，检查 Action 的 RDF 定义、SQL 写映射和工作流引用。用 `dyontop action --check` 核对 PostgreSQL 中实际存在的写映射列及审计表。
- **执行控制台** 显示实时阶段、耗时条、错误信息、查询结果或 Action 回执。运行历史保存在当前页面会话。按 `Ctrl+Enter` 或 `⌘+Enter` 运行当前检查。

### 从查询结果找到适用的 Action

![Studio 从订单对象生成审批建议，填入大整数订单键、默认备注并显示已预检的行版本](assets/studio-object-suggestions.png)

1. 按订单样例部署 PostgreSQL Action 服务并加载 `workflows.yaml`。Studio 默认连接本机 `8090`，可用 `./dyontop studio --action-port 8092` 指定另一端口。 [PostgreSQL 与工作流部署](09-configured-workflows.md)
2. 运行包含对象 IRI 的 SELECT，例如样例中的 `?order`。点击结果里的 IRI，Studio 会依据当前身份、目标类型和实时 ASK 整理建议。如果启动时已配置令牌，点击后会自动检查。
3. 选择一项通过预检的建议。Studio 带出对象键和已发布的参数默认值，显示已预检的行版本。还有必填参数时，表单会聚焦到待补的输入。对未通过前置条件的 Action，建议卡片会显示原因。
4. 核对并确认后，服务再次核验目标、输入、版本和 ASK，事务提交后显示执行 ID。点击 **刷新查询结果** 可读取更新后的数据。如果结果待核对，使用 **重试本次提交** 取回原回执。

要在 SPARQL 中看到写回结果，把 Studio 的读连接指向订单样例使用的同一个 PostgreSQL 库，并使用 `org.postgresql.Driver` 和相应的测试库连接信息。将该工作区保存为 ZIP，后续可直接载入。运行订单查询观察 `PENDING` 转为 `APPROVED`，同时检查版本增加。

也可以从 Action 栏加载发布目录，或手动使用类型化表单和原始 JSON。编辑建议中的值后重新预检，整型键和十进制值保留精度。编辑写映射或自动化之后，用导出的配置启动 Action 服务。 [产品对比与实库验证](12-product-review.md)
