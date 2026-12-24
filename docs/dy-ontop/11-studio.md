# Dynamic Ontop Studio

Preview 13 的 **问 Agent** 使用 Orca 进程管理和 Bot 事件解析，沿用本机 CLI 的登录。可以导入 PDF、Word，也可以直接连接 SPARQL 和 Neo4j 图谱。打开 **示例 → 设备维保文档**，用内置资料试用提取、对齐和审阅。原生包内置 Java、Agent 运行环境、JDBC 驱动和示例专用 PostgreSQL。 [桌面版发布页](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/tag/dyontop-studio-v0.1.0-preview.13) · [多源接入指南](15-mixed-sources.md)

功能导览使用中文桌面实录，按章节演示本体图谱、数据库接入、Action、执行回执、表单建模、自动化和分屏工作区。中文说明和轻量界面音效与实际操作对齐，播放器还可切换英文字幕。 [下载 1 分 25 秒功能导览](https://raw.githubusercontent.com/VKG-Is-All-You-Need/dy-ontop/refs/heads/dy-ontop/studio/docs/dy-ontop/assets/dy-ontop-studio-guide-zh.mp4)

新的 Agent 导览从创建项目开始，演示资料导入、项目版本、界面提示、项目 Skill、MCP、本体关系和 Action 回执。视频采用开发版桌面实录，含中文说明、英文字幕和章节。 [观看 Agent 导览](https://raw.githubusercontent.com/VKG-Is-All-You-Need/dy-ontop/refs/heads/dy-ontop/studio/docs/dy-ontop/assets/dy-ontop-studio-agent-zh.mp4)

## 启动

在 GitHub Releases 中打开预览版的 **Assets**，选择对应的平台文件。

| 平台 | 打开方式 |
| --- | --- |
| Windows x64 | 安装后从开始菜单启动 **Dy-Ontop Studio**。便携 ZIP 解压后可直接打开 `Dy-Ontop Studio.exe`。 [安装包](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.13/dyontop-studio-v0.1.0-preview.13-windows-x64.msi) · [便携 ZIP](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.13/dyontop-studio-v0.1.0-preview.13-windows-x64.zip) |
| Apple 芯片 Mac | 解压并打开 `Dy-Ontop Studio.app`。 [Apple 芯片版 ZIP（Preview 11）](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.11/dyontop-studio-v0.1.0-preview.11-macos-arm64.zip) |
| Intel Mac | 解压并打开 `Dy-Ontop Studio.app`。 [Intel Mac ZIP](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.13/dyontop-studio-v0.1.0-preview.13-macos-x64.zip) |
| Linux x64 | 解压后打开包内 `bin/Dy-Ontop Studio`。 [Linux 下载](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.13/dyontop-studio-v0.1.0-preview.13-linux-x64.tar.gz) |

可使用发布页提供的 SHA-256 文件校验下载。Windows 或 macOS 可能在首次打开时要求系统确认。退出 Studio 后可删除便携版的解压目录。

## 从业务图谱处理采购

1. 启动 Studio，从侧栏打开 **业务本体**。开发版也可以从 **问 Agent** 直接点 **试用采购示例**，在独立工作区打开采购图谱。用 **对象模型** 看采购单、供应商和仓库的类型关系，再切回 **业务对象** 看实际记录。点选节点查看业务属性和服务端检查过的动作。
2. 选择 **Northline Supply**，核对并提交 **暂停供货**。回执显示供应状态和记录版本的变化，并复核最多四个已显示的相邻对象所受的影响。
3. 点选关联的 **Warehouse safety equipment** 采购单。审批按钮会显示阻止原因。回到供应商执行 **恢复供货**，再尝试审批。图上的业务关系与动作前置条件使用相同的本体和映射。

图谱按类型取有限的对象并分页式展开关系。实时计数表示正在画布上查看的对象及连线。卡片名称按显示宽度换行，将鼠标悬停在卡片上或选中后可查看完整名称。窄分屏下可点击 **适应画布** 查看全图。执行回执登记已提交的动作，属性和邻居状态来自提交后的读取和复核。 [桌面实录](https://raw.githubusercontent.com/VKG-Is-All-You-Need/dy-ontop/refs/heads/dy-ontop/studio/docs/dy-ontop/assets/dy-ontop-studio-demo.mp4)

开发版把可进入审阅的动作排在前面，并在 **暂不可用** 下列出已知的业务阻止原因。执行回执分开显示当前对象的变更和关联动作的状态变化。点 **查看审计回执** 会在时间线选中同一笔执行。

## 用表单配置本体和动作

- **业务设计 → 对象与关系** 可添加对象类型、数据属性和关系定义，也可更新业务名称与说明。表单提交产生 OWL 草稿，点击 **应用并查看图谱** 检查模型，或导出 ZIP。
- **接入工作区** 可以从带主键的单表生成对象映射。连接数据库后选择主表，再点 **生成多表本体图**，可选择两到八张表，从指向完整目标主键的已声明外键生成读关系。手工添加的关系定义可以和已有读映射一起使用。
- **业务设计 → 已发布动作** 显示目标对象、输入类型和必填项。可把已有动作选作业务待办默认动作。复杂的写入和规则配置仍由 Action 服务发布，Studio 负责按身份检查和提交。
- **工具 → 源码与诊断** 打开 OWL、映射和 Action 文件编辑器。业务设计页面也提供草稿检查和导出。

对象图的探索借鉴了 Neo4j Bloom 的类型视角与邻居展开。动作界面参考 Foundry OSDK 的先校验再执行，以及执行后反馈对象编辑的流程。原生桌面图谱使用 JGraphX 绘制，用 Eclipse Layout Kernel 的分层算法排布对象、正交连线和关系标签。提交动作后如果关系图结构相同，Studio 保留连线路径和当前视角。 [Neo4j Bloom 的 Perspectives](https://github.com/neo4j/docs-bloom/blob/main/modules/ROOT/pages/bloom-perspectives/bloom-perspectives.adoc) · [Foundry OSDK Action 源码](https://github.com/palantir/osdk-ts/blob/main/packages/client/src/actions/applyAction.ts) · [JGraphX](https://github.com/jgraph/jgraphx) · [ELK Layered](https://github.com/eclipse-elk/elk/tree/v0.9.1/plugins/org.eclipse.elk.alg.layered)

## 桌面工作区

1. 从 **文件 → 新建工作区** 接入一套数据库，或用 **打开工作区** 选择已有 ZIP。也可在启动时重复传入 `--workspace` 打开多个 ZIP。侧栏列出已打开或保存的工作区。
2. 选中工作区，再从侧栏打开 **业务本体图谱**、**业务待办**、**业务设计** 或 **接入工作区**。这些页面以标签页打开，菜单和命令面板作用于当前选中的工作区。
3. 在标签栏内拖动可调整顺序。拖到另一分屏中间可合并标签组，拖到边缘可上下或左右拆分。拖动分隔条可调整区域大小。
4. 启用 **启动时恢复工作区、标签页和分屏** 后，重开软件会恢复布局。各工作区用自己的数据库连接、本体和已发布 Action，缺少本次会话凭据的工作区会显示重新连接入口。

`Ctrl+K` 或 `⌘K` 打开命令面板，`Ctrl+W` 或 `⌘W` 关闭当前标签。可从 **设置** 切换显示语言和待办筛选。 [新版双工作区演示](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.8/dy-ontop-studio-demo.mp4)

Studio 移植了 Orca 的标签组拆分树、空组收拢、标签跨组移动和区域判定规则，以 Swing 标签页和分屏承载 Dynamic Ontop 的业务界面。上游采用 MIT 许可，软件包内保留其许可证。 [Orca 标签组源码](https://github.com/stablyai/orca/tree/7922f6f77b9e7f284f32427bffdbfb2ac43133ff/src/shared/workspace-layout/tab-groups) · [Orca 拖放区域源码](https://github.com/stablyai/orca/blob/7922f6f77b9e7f284f32427bffdbfb2ac43133ff/src/renderer/src/components/tab-group/drag/tab-drop-zone.ts)

### 外观和工作区侧栏

开发版默认使用浅色主题。在窗口顶部点当前主题，即可选择浅色、深色或跟随系统。也可以通过 **视图 → 外观** 或设置修改。跟随系统读取 Windows、macOS 或 GNOME 的外观设置，并在回到窗口时更新。图谱、动作回执、待办表格和语法编辑器使用同一套主题，切换时保留选中的业务对象和正在编辑的草稿。

窗口顶部的 **侧栏** 按钮可以为图谱和分屏腾出空间。快捷键是 **Ctrl+反斜杠**，macOS 使用 **⌘+反斜杠**。Studio 会在下次打开时恢复主题和侧栏状态。外观设置参照了 Orca 的即时切换和独立侧栏层次。 [Orca 外观控件源码](https://github.com/stablyai/orca/blob/7922f6f77b9e7f284f32427bffdbfb2ac43133ff/src/renderer/src/components/settings/appearance/themes/AppearanceThemeControl.tsx)

侧栏、工作区标签和图谱工具栏共用 Orca 也在使用的 Lucide 图标。侧栏采用常驻的命令入口，工作区和标签各自标明选中状态。Studio 通过 FlatLaf 绘制这些控件，随桌面缩放。安装包包含 Lucide 1.94.0 的图标子集及许可。 [Orca 侧栏源码](https://github.com/stablyai/orca/blob/5052fabcaf5f09b5ce1f3bece8f25e68f1559787/src/renderer/src/components/sidebar/chrome/SidebarHeader.tsx) · [Orca 标签组头部源码](https://github.com/stablyai/orca/blob/5052fabcaf5f09b5ce1f3bece8f25e68f1559787/src/renderer/src/components/tab-group/panel/TabGroupHeaderStrip.tsx) · [Lucide](https://lucide.dev/) · [FlatLaf](https://www.formdev.com/flatlaf/)

图谱右侧先显示当前对象，再显示动作结果和关联影响。在回执里点 **查看审计回执**，即可打开同一次操作的执行人、对象版本和行数。也可以复制完整执行 ID，稍后到 **版本与审计** 查找。

| 浅色 | 深色 |
| --- | --- |
| [![浅色桌面显示本体图谱和供应商动作回执](assets/studio-appearance-light.jpg)](assets/studio-appearance-light.jpg) | [![深色桌面显示同一图谱、选中对象和动作回执](assets/studio-appearance-dark.jpg)](assets/studio-appearance-dark.jpg) |

## 更新 Studio

Studio 启动后会在后台检查 GitHub Releases。也可以点 **帮助 → 检查更新**。有适用于当前系统的新版时，点 **下载并安装**。Studio 校验安装包，按正常退出流程保存工作区，完成更新后重新打开。可以在设置里关闭启动时的自动检查。

Windows 安装版使用 MSI 完成原位升级。便携包会把升级前的应用目录保存在旁边的 `.dyontop-previous-…` 文件夹，以便回看。项目版本、工作区和业务数据按原位置访问。

## Windows 卸载

退出 Studio 后，在 **设置 → 应用 → 已安装的应用** 中找到 **Dy-Ontop Studio**，选择卸载。勾选 **同时清理本地数据** 会移除自动保存的工作区目录、标签页布局、偏好设置和已校验的 JDBC 缓存。此选项默认关闭。卸载会保留你自己的数据库和导出的工作区文件。

## 接入自己的业务数据

开发版可从 **工具** 菜单打开 **用 AI 创建虚拟知识图谱** 或 **用 AI 草拟 Action**。Studio 会带出当前工作区的对象和表，生成后可先看业务名称、状态变化和执行角色，再打开只读图谱或暂存 Action。 [AI CLI 使用说明](13-ai-cli.md)

从侧栏的 **Agent 工作区** 可以预览和关联项目 Skill、复制原生命令、查看 CLI 接入方式。命令行可浏览实际对象及关联、生成工作区和草拟 Action，再经发布服务预检与提交。 [项目 Skill、CLI 与 MCP](14-agent-workspace.md)

从侧栏的 **问 Agent** 可以直接描述目标，例如「导入当前文件夹的资料」「生成预约图谱」或者「审阅 75 号预约，时长 45 分钟」。你可以用内置助手处理常见任务，也可以让已配置的 AI CLI 理解请求。Agent 生成的导入草稿可以直接打开常规工作区，继续使用表单接入或维护。 [两个桌面入口](14-agent-workspace.md#两个桌面入口)

开发版在 **问 Agent** 首页提供采购示例、新建项目、导入资料和打开已有项目。创建或导入完成后，跟随回复里的按钮继续导入、设置连接、生成图谱或浏览对象。首页借鉴了 VS Code 的启动任务和 Orca 的工作区入口。图谱和审计采用类似 DBeaver 的内容区与详情并排布局。 [VS Code 启动页源码](https://github.com/microsoft/vscode/blob/281d13b6dbb0010824c5a15b782d9f71639e9008/src/vs/workbench/contrib/welcomeGettingStarted/browser/gettingStarted.ts) · [Orca 工作区入口源码](https://github.com/stablyai/orca/blob/75757bfa7eca24d147e346d69639554a62cc68a2/src/renderer/src/components/sidebar/worktree-list/listing/EmptyState.tsx) · [DBeaver 结果与详情布局源码](https://github.com/dbeaver/dbeaver/blob/38bf9de7af777cd4959c6a92be4c983d4163e52b/plugins/org.jkiss.dbeaver.ui.editors.data/src/org/jkiss/dbeaver/ui/controls/resultset/ResultSetViewer.java)

从侧栏打开 **版本与审计**，或按 **Ctrl+6**（macOS 用 **⌘6**）。**项目版本** 显示已保存的配置和变化，可以选取旧版恢复为新版本。**Action 审计** 通过当前身份查询发布服务的操作记录。也可以在 **问 Agent** 中说「查看项目版本」或「查看操作审计」。 [项目回溯](14-agent-workspace.md#新建项目与回溯)

想知道操作位置时，可以问「指给我看怎么导入」或「回执在哪里」。气泡会指向当前工作区的控件或信息，支持逐条浏览和关闭。在常规工作区也可用 **帮助 → 显示界面引导** 查看当前页面的提示。 [界面引导](14-agent-workspace.md#让-agent-指给你看)

在 **业务本体** 点 **接入自己的数据**，也可以从侧栏直接打开 **接入工作区**。业务待办使用一个默认对象类型和已发布动作，图谱可以浏览其余已映射对象，并按当前角色检查各对象可执行的动作。

1. 填写读库的 JDBC URL、驱动、用户名和密码。DuckDB 和 PostgreSQL 驱动随桌面包提供。其他支持的 JDBC 读源可通过界面安装驱动。
2. 输入操作服务 URL 和会话令牌，点击 **加载已发布的操作**。远程服务使用 HTTPS，同机开发服务可以使用回环地址上的 HTTP。现场写入由服务端已发布的 PostgreSQL 参数化 SQL 写映射和调用者权限决定。 [PostgreSQL 与工作流部署](09-configured-workflows.md)
3. 加载已有的 OWL 本体与 Ontop OBDA 或 R2RML 映射，再点 **查找对象**。可通过 **导入 Studio ZIP** 或 **使用当前配置** 载入配置。还可以选中已发布的操作，从 **查找表** 选择带声明主键的表，再点 **生成表映射**。Studio 会带入操作的对象类和行 IRI 模板，并从 JDBC 元数据推断可唯一匹配的键和显示名称。需要手工指定时，在花括号中填写实际列名，并包含复合主键的每一列。
4. 点击 **打开业务工作区**。Studio 会记住上次使用的工作区。可通过 **打开已保存的工作区** 复用已有业务工作区 ZIP。保存的业务工作区 ZIP 不包含 JDBC 密码或操作令牌。重新打开时按需输入本次会话的凭据。

## 从业务待办执行操作

选择对象查看详情和操作状态。默认 **待办** 视图显示可处理或需要补充信息的对象，切换到 **全部对象** 可以查看本页未满足条件的对象。打开操作后，Studio 根据发布目录生成类型化表单。补充必填信息后，核对对象、参数和检查结果，再确认提交。服务在写入前复核权限和前置条件。提交完成后可查看回执及其执行 ID，并刷新查看更新后的对象。日常操作通过列表、详情和表单完成。

## 试用内置示例

从 **示例** 菜单或侧栏打开 **订单示例**，可选择订单、核对条件、确认审批并查看回执。同处提供 **库存** 和 **自动化** 示例。订单与自动化示例使用本机独立的临时 PostgreSQL 数据库。自动化由已提交的订单创建事件触发。 [内置订单示例视频](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.5/dy-ontop-studio-demo.mp4)

## 高级工作台

需要查看 SPARQL、Ontop 生成的 SQL 或工作区配置时，打开 **工具 → 源码与诊断**。使用自己的业务数据时，按部署指南配置 PostgreSQL Action 服务、调用者身份和权限。 [PostgreSQL 与工作流部署](09-configured-workflows.md)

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
