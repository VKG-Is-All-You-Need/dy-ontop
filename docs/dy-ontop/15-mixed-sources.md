# 多源接入与外部图谱

在 **问 Agent → 导入资料** 选择一个文件或目录。Studio 识别数据格式，并列出准备导入的文件。保留需要的来源后点 **导入所选数据**，再打开业务本体图谱。可以把 CSV、JSON、文本和 RDF 放进同一个项目，沿所选对象的关系和属性查看数据。

| 来源 | 在 Studio 中的表示 |
| --- | --- |
| CSV | 每行一个业务记录，以表头生成属性。原始字符串保留前导零及带引号字段 |
| JSON、JSONL、NDJSON | 对象、嵌套对象与数组用可浏览的对象和属性表示。数值与布尔值保留数据类型 |
| Markdown、纯文本 | 文档和段落对象，以文件名、行号与原文记录证据 |
| Turtle、N-Triples、N-Quads、TriG、JSON-LD | 保留原有 IRI、文字类型、语言标签和已有命名图。JSON-LD 使用内联上下文 |
| OWL 本体与 JDBC 数据源 | 沿用现有本体和 OBDA／R2RML 工作区形式，可与文件快照一起查询 |

含本体声明的 Turtle 进入本体角色。可以用 `*.facts.ttl` 明确标记实例数据。业务应用可以将外部图谱导出为 RDF 后导入。外部 IRI 继续作为语义标识，JSON 和文本使用项目工作区内的来源标识。需要对齐两个领域模型时，保留原 IRI 并在本体中建立经审阅的等价或子类关系。

```mermaid
flowchart LR
    Files[CSV、JSON、文本和外部 RDF] --> Review[选择并预览来源]
    Review --> Facts[带来源的 RDF 快照]
    Facts --> Query[Ontop 查询]
    OWL[OWL 本体] --> Query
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

从 `dyontop agent mcp --import-dir ./inputs` 启动的 Agent 用 `workspace_import_preview` 检查文件，调用 `workspace_import` 时传入同样的 `sources.data`。随后同一会话可用 `workspace_schema`、`workspace_graph` 和 `workspace_neighbors` 浏览快照。工作区的 `facts.nq` 进入现有版本和导出流程。Studio 的内置 Codex Bot 读取已选项目中的快照和实时数据。

## 实现依据

- **分开保存输入、对象和动作。** Foundry 的公开 SDK 分别提供媒体项、含数据源的对象类型和版本化 Action。Studio 将文件证据保存为项目事实，将业务对象放进可查询的本体。写入继续由已发布 Action 处理。 [Foundry 媒体集](https://github.com/palantir/foundry-platform-python/blob/00689d4ef4b067438694b2f273ed33927012b357/foundry_sdk/v2/media_sets/media_set.py) · [Foundry 对象类型](https://github.com/palantir/foundry-platform-python/blob/00689d4ef4b067438694b2f273ed33927012b357/foundry_sdk/v2/ontologies/object_type.py) · [Foundry Action](https://github.com/palantir/foundry-platform-python/blob/00689d4ef4b067438694b2f273ed33927012b357/foundry_sdk/v2/ontologies/action.py)
- **把异构来源变成可复现的映射。** RML 用逻辑来源、记录迭代和字段规则描述 CSV、JSON、XML 等数据的 RDF 映射。这里用 OpenCSV、Jackson 和 RDF4J 实现本地文件的确定性映射，生成 N-Quads 后复用 Ontop 的事实加载器。 [RML 论文](https://ceur-ws.org/Vol-1184/ldow2014_paper_01.pdf) · [RMLMapper 来源适配器](https://github.com/RMLio/rmlmapper-java/tree/ce5494f7f730aa2d1d3e9892945dffac15f2f746) · [Ontop 事实加载](../../mapping/owlapi/src/main/java/it/unibz/inf/ontop/injection/impl/OntopMappingOntologyConfigurationImpl.java)
- **先保留证据，再对齐领域语义。** EDC 把文本知识图谱构建拆成抽取、定义和规范化。当前版本提供有行号的文本证据与确定性字段转换。领域映射可以在 Studio 中审阅，再决定哪些业务关系和规则应发布。 [Extract, Define, Canonicalize](https://arxiv.org/abs/2404.03868) · [JSON-LD 1.1](https://www.w3.org/TR/json-ld11/)

本地快照适用于可审阅、可复制的数据片段，每个工作区最多 1 MiB、每次导入最多 6,000 条 RDF 事实。刷新文件数据时重新导入并保存项目版本。持续变化的大数据使用 JDBC 映射，其他图谱可通过 RDF 快照接入。命名图可以使用 SPARQL 的 `GRAPH` 查询。
