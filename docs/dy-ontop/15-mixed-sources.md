# 多源接入与外部图谱

在 **问 Agent → 导入资料** 选择一个文件或目录。Studio 识别数据格式，并列出准备导入的文件。保留需要的来源后点 **导入所选数据**，再打开业务本体图谱。可以把 CSV、JSON、文本和 RDF 放进同一个项目，沿所选对象的关系和属性查看数据。

| 来源 | 在 Studio 中的表示 |
| --- | --- |
| CSV | 每行一个业务记录，以表头生成属性。原始字符串保留前导零及带引号字段 |
| JSON、JSONL、NDJSON | 对象、嵌套对象与数组用可浏览的对象和属性表示。数值与布尔值保留数据类型 |
| Markdown、纯文本 | 文档和段落对象，以文件名、行号与原文记录证据 |
| PDF、Word | 从可选中文本的 PDF 读取页码与原文，从 Word `.docx` 和 `.doc` 读取段落，`.docx` 还保留表格行。每份文档支持 16 MiB，PDF 至多 100 页 |
| Turtle、N-Triples、N-Quads、TriG、JSON-LD | 保留原有 IRI、文字类型、语言标签和已有命名图。JSON-LD 使用内联上下文 |
| SPARQL 端点、Neo4j | 直接连接并读取可预览的 RDF 快照。Neo4j 通过官方 Query API 把节点标签、属性与关系转换为 RDF |
| OWL 本体与 JDBC 数据源 | 沿用现有本体和 OBDA／R2RML 工作区形式，可与文件快照一起查询 |

含本体声明的 Turtle 进入本体角色。可以用 `*.facts.ttl` 明确标记实例数据。业务应用可以将外部图谱导出为 RDF 后导入。外部 IRI 继续作为语义标识，JSON 和文本使用项目工作区内的来源标识。需要对齐两个领域模型时，保留原 IRI 并在本体中建立经审阅的等价或子类关系。

## 审阅文档或外部图谱

1. 在已有本体的工作区打开 **问 Agent → 导入资料**，选择 PDF 或 Word 文件，再点 **提取并预览**。也可以通过 **示例 → 设备维保文档** 直接体验同一个流程。
2. 在 **建议入图** 中选择对象或关系，查看建议的本体类型、原文摘录及页码、段落或表格行。已存在且类型与名称唯一匹配的对象沿用原来的 IRI。取消对象时，依赖它的关系会自动取消。
3. 确认 **导入已审阅的事实** 后，所选对象和关系进入工作区图谱。导入的证据随工作区保存，图谱关系的入图事实引用原文片段。

默认提取在本机完成，使用已有本体的关系名称及定义域和值域识别文档中的明确表述。勾选 **用官方 Codex CLI 分析所选文档的摘录** 时，已登录的本机 CLI 接收有界摘录和本体名称，输出仍走同一审阅。扫描件可先转换为带文本层的 PDF。设备维保示例用一份安装记录和一份交接单展示如何复用现有泵和场站，再补录新的维保关系。

从 **问 Agent → 连接 SPARQL 或 Neo4j 图谱** 填写服务地址。SPARQL 使用标准查询端点，支持 HTTP Basic 或 Bearer。Neo4j 使用启用 Query API 的 HTTP(S) 服务，例如本机的 `http://localhost:7474`，再选择数据库。凭据仅在本次请求中使用，远程认证使用 HTTPS。SPARQL 预览最多 500 条事实，Neo4j 预览最多 100 个节点和 250 条关系。Studio 读取后展示本体类型及关系的对齐建议，确认后的映射作为附加事实进入 Ontop。导入是由操作者发起的快照。 [Neo4j Query API](https://neo4j.com/docs/query-api/current/query/)

```mermaid
flowchart LR
    Documents[PDF 与 Word] --> Review[审阅对象、关系和来源证据]
    External[SPARQL 端点与 Neo4j] --> Review
    OWL[OWL 本体] --> Review
    Review -->|确认对齐建议| Facts[带来源的 RDF 快照]
    Files[CSV、JSON、文本和 RDF 文件] -->|确认文件| Facts
    Facts --> Query[Ontop 查询]
    OWL --> Query
    OBDA[JDBC 与 OBDA 映射] --> Query
    Query --> Graph[业务图谱与 Agent]
    Graph --> Action[已发布 Action 的预检与审阅]
    Action --> PG[PostgreSQL 事务与审计]
```

CSV 与 JSON 行、文档段落的标识按文件内的位置生成。JSON 标量数组在图谱中表现为同一属性的多个值。需要稳定地跨来源识别业务对象时，可使用外部图谱的原始 IRI，或使用 JDBC 主键映射生成对象 IRI。

## CLI 与 MCP

```sh
dyontop workspace import-preview --import-dir ./inputs
dyontop workspace import --import-dir ./inputs \
  --sources '{"data":["equipment.jsonl","maintenance.md","partner.trig"]}' \
  --save-as sources.zip
dyontop workspace graph --workspace ./inputs/sources.zip
dyontop workspace neighbors --workspace ./inputs/sources.zip --iri 'urn:partner:service-team'
```

从 `dyontop agent mcp --import-dir ./inputs` 启动的 Agent 用 `workspace_import_preview` 检查文件，调用 `workspace_import` 时传入同样的 `sources.data`。绑定现有工作区后可把所选资料加入它的快照。随后用 `workspace_document_review` 查看本地提取建议，或用 `workspace_schema`、`workspace_graph` 和 `workspace_neighbors` 浏览。工作区的 `facts.nq` 进入现有版本和导出流程。

```sh
dyontop workspace document-review --workspace inputs/sources.zip
dyontop workspace document-accept --workspace inputs/sources.zip \
  --review-id "$review_id" --include all --confirm --out reviewed.zip
dyontop workspace graph-source --workspace reviewed.zip \
  --graph-kind sparql --graph-url https://example.org/sparql
dyontop workspace graph-source --workspace reviewed.zip \
  --graph-kind neo4j --graph-url http://localhost:7474 --graph-database neo4j --graph-user reader
```

CLI 从 `DYONTOP_GRAPH_PASSWORD` 读取图谱凭据。指定 `--out` 时附上刚才返回的 `--review-id` 和 `--confirm`，只导出本次审阅的内容。可用 `--include` 传入逗号分隔的条目 ID，或选用 `all`、`none`。如果来源或对齐建议变化，重新预览。桌面确认直接使用预览时已读入的快照。

## 实现依据

- **分开保存输入、对象和动作。** Foundry 的公开 SDK 分别提供媒体项、含数据源的对象类型和版本化 Action。Studio 将文件证据保存为项目事实，将业务对象放进可查询的本体。写入继续由已发布 Action 处理。 [Foundry 媒体集](https://github.com/palantir/foundry-platform-python/blob/00689d4ef4b067438694b2f273ed33927012b357/foundry_sdk/v2/media_sets/media_set.py) · [Foundry 对象类型](https://github.com/palantir/foundry-platform-python/blob/00689d4ef4b067438694b2f273ed33927012b357/foundry_sdk/v2/ontologies/object_type.py) · [Foundry Action](https://github.com/palantir/foundry-platform-python/blob/00689d4ef4b067438694b2f273ed33927012b357/foundry_sdk/v2/ontologies/action.py)
- **把异构来源变成可复现的映射。** RML 用逻辑来源、记录迭代和字段规则描述 CSV、JSON、XML 等数据的 RDF 映射。这里用 OpenCSV、Jackson 和 RDF4J 实现本地文件的确定性映射，生成 N-Quads 后复用 Ontop 的事实加载器。 [RML 论文](https://ceur-ws.org/Vol-1184/ldow2014_paper_01.pdf) · [RMLMapper 来源适配器](https://github.com/RMLio/rmlmapper-java/tree/ce5494f7f730aa2d1d3e9892945dffac15f2f746) · [Ontop 事实加载](../../mapping/owlapi/src/main/java/it/unibz/inf/ontop/injection/impl/OntopMappingOntologyConfigurationImpl.java)
- **先保留证据，再对齐领域语义。** EDC 把文本知识图谱构建拆成抽取、定义和规范化。Studio 用本体提出对象与关系建议，每项附文档位置及摘录。用户可以审阅建议、选择要入图的事实，来源证据随工作区保存。 [Extract, Define, Canonicalize](https://arxiv.org/abs/2404.03868) · [JSON-LD 1.1](https://www.w3.org/TR/json-ld11/)

本地快照适用于可审阅、可复制的数据片段，每个工作区最多 1 MiB、每次导入最多 6,000 条 RDF 事实。刷新文件数据时重新导入并保存项目版本。持续变化的大数据使用 JDBC 映射，其他图谱可通过 RDF 快照接入。命名图可以使用 SPARQL 的 `GRAPH` 查询。
