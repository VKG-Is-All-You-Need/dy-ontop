export type LocalizedText = { zh: string; en: string }

export type OntologyPromptGroupId = 'inspection' | 'sparql' | 'ingestion' | 'evolution'

export type OntologyPromptPreset = {
  id: string
  title: LocalizedText
  prompt: LocalizedText
}

export type OntologyPromptGroup = {
  id: OntologyPromptGroupId
  title: LocalizedText
  description: LocalizedText
  prompts: readonly [OntologyPromptPreset, OntologyPromptPreset]
}

export function pickGuideText(item: LocalizedText, chinese: boolean): string {
  return chinese ? item.zh : item.en
}

export const ONTOLOGY_GUIDE_SUBTITLE: LocalizedText = {
  zh: '围绕当前项目的本体模型、虚拟知识图谱查询、多源文档对齐与受控动作开展协作；点击下方预设可填入输入框或复制提示词。',
  en: 'Collaborate on ontology models, virtual knowledge graph queries, multi-source document alignment, and governed actions; insert a preset into the prompt editor or copy it.'
}

export const ONTOLOGY_GUIDE_GOVERNANCE_NOTE: LocalizedText = {
  zh: '智能体通过内置 dyontop MCP 工具按「先检视、再暂存草稿」流程协作：所有 *_propose 工具仅将变更暂存在项目 .dyontop/ 目录下，不会自动发布或写入业务数据库；正式应用须由操作者在工作台确认。',
  en: 'Agents collaborate through built-in dyontop MCP tools in inspect-then-propose order. All *_propose tools stage non-destructive drafts under .dyontop/ without publishing or mutating business databases; operator confirmation in the workbench is required to apply or publish.'
}

export const ONTOLOGY_PROMPT_GROUPS: readonly OntologyPromptGroup[] = [
  {
    id: 'inspection',
    title: {
      zh: '本体模型与映射检视',
      en: 'Ontology & Mapping Inspection'
    },
    description: {
      zh: '梳理当前工作区的对象类型、关系属性与底层数据源映射定义，核查概念层建模覆盖范围与类型约束。',
      en: 'Inspect object types, link properties, and underlying data-source mappings in the active workspace to review conceptual coverage and schema constraints.'
    },
    prompts: [
      {
        id: 'inspection-overview',
        title: {
          zh: '工作区概念与关系总览',
          en: 'Workspace Schema & Topology'
        },
        prompt: {
          zh: '请调用当前项目的 dyontop 工作区工具（workspace_info、workspace_schema、workspace_sources_list 与 workspace_ontology_inspect(view="summary")），梳理对象类型、数据属性与关系拓扑；若存在 JDBC 关系数据源，再调用 workspace_tables 列出物理表与主键结构。',
          en: 'Use the dyontop workspace tools (workspace_info, workspace_schema, workspace_sources_list, and workspace_ontology_inspect with view="summary") to summarize modeled object types, data properties, and relationship topology; if a JDBC source is configured, call workspace_tables to list relational tables and primary keys.'
        }
      },
      {
        id: 'inspection-validate',
        title: {
          zh: '本体与映射一致性校验',
          en: 'Ontology & Mapping Validation'
        },
        prompt: {
          zh: '请依次调用 workspace_validate 与 workspace_ontology_inspect(view="mappings")，检查当前本体模型、OBDA 映射、SHACL 约束与动作草稿的一致性，汇总类定义域、值域、属性引用及复合 IRI 模板存在的冲突或缺失声明。',
          en: 'Call workspace_validate and workspace_ontology_inspect(view="mappings") to check consistency across the ontology model, OBDA mappings, SHACL shapes, and action drafts, reporting any domain, range, property-reference, or composite IRI template issues.'
        }
      }
    ]
  },
  {
    id: 'sparql',
    title: {
      zh: '虚拟图谱查询与 SQL 改写',
      en: 'VKG SPARQL & SQL Rewriting'
    },
    description: {
      zh: '通过内嵌 Ontop 引擎直接执行只读 SPARQL 查询并生成 SQL 改写计划，无需预先手动启动外部 SPARQL 端口。',
      en: 'Execute read-only SPARQL queries and inspect Ontop SQL reformulation plans directly through the embedded engine without manually starting an external SPARQL HTTP port.'
    },
    prompts: [
      {
        id: 'sparql-neighbors',
        title: {
          zh: '实例图谱检索与邻接关联分析',
          en: 'Instance Graph & Neighbor Links'
        },
        prompt: {
          zh: '请调用 workspace_graph、workspace_objects、workspace_object 与 workspace_neighbors 检索当前虚拟知识图谱中的代表性业务对象及其上下游邻接关系，再结合 workspace_query 与项目内 .rq 脚本执行只读关联查询核验。',
          en: 'Call workspace_graph, workspace_objects, workspace_object, and workspace_neighbors to inspect representative business instances and incoming/outgoing links, then run a read-only join check via workspace_query aligned with the project .rq scripts.'
        }
      },
      {
        id: 'sparql-plan',
        title: {
          zh: 'SPARQL 下推与 SQL 改写计划',
          en: 'SPARQL Query & SQL Plan'
        },
        prompt: {
          zh: '请围绕核心对象类型与关联属性编写只读 SPARQL 查询，分别调用 workspace_query 与 workspace_plan 获取查询结果与 Ontop SQL 改写计划，说明概念属性如何映射到底层表连接、Lenses 视图或 facts.nq 事实快照。',
          en: 'Write a read-only SPARQL query joining core object types and link properties, call both workspace_query and workspace_plan to retrieve results and the Ontop SQL reformulation plan, and explain how conceptual properties map to table joins, Lenses, or facts.nq snapshots.'
        }
      }
    ]
  },
  {
    id: 'ingestion',
    title: {
      zh: '多源数据与文档事实导入',
      en: 'Multi-Source & Document Ingestion'
    },
    description: {
      zh: '扫描项目目录内可导入的关系表、RDF 文件与 PDF/Word 技术文档，组装新工作区草稿或抽取附原文出处的候选事实供人工审阅确认。',
      en: 'Scan relational tables, RDF files, and PDF/Word technical documents in the project directory to stage workspace drafts or extract source-quoted candidate facts for human review.'
    },
    prompts: [
      {
        id: 'ingestion-preview',
        title: {
          zh: '项目目录多源资料扫描与草稿组装',
          en: 'Source Preview & Draft Package'
        },
        prompt: {
          zh: '请先调用 workspace_import_preview 与 workspace_sources_list 扫描当前项目目录中的本体、RDF 事实、查询脚本、表格与技术文档；如需重新组装，请调用 workspace_import 并通过 save-as 传入新的 .zip 文件名（不含路径分隔符），保留现有工作区不被覆盖。',
          en: 'Call workspace_import_preview and workspace_sources_list to scan ontology files, RDF facts, query scripts, tables, and documents in this project directory; to repackage, call workspace_import with save-as set to a new .zip filename (no slashes) without overwriting the active workspace.'
        }
      },
      {
        id: 'ingestion-documents',
        title: {
          zh: 'PDF / Word 文档候选事实抽取',
          en: 'Document Fact Extraction & Quotes'
        },
        prompt: {
          zh: '请调用只读工具 workspace_document_review 分析已纳入工作区的 PDF 或 Word 文档，对照本体类与关系属性列出候选实体及关联事实、来源文件名、页码/段落锚点与原文引用，供操作者在工作台逐条确认入图。',
          en: 'Call the read-only workspace_document_review tool to analyze PDF or Word documents against the ontology classes and relationships, listing candidate entities and facts with filenames, page/section anchors, and verbatim quotes for operator confirmation in the workbench.'
        }
      }
    ]
  },
  {
    id: 'evolution',
    title: {
      zh: '本体演进与受控动作预检',
      en: 'Schema Evolution & Action Preflight'
    },
    description: {
      zh: '先检视基线状态，再在 .dyontop/ 隔离草稿中增量扩展管道、本体模型、函数与动作契约；正式发布与业务执行始终由操作者确认。',
      en: 'Inspect baseline state first, then stage incremental pipeline, ontology, function, and action changes under .dyontop/; publishing and business execution always require operator confirmation.'
    },
    prompts: [
      {
        id: 'evolution-draft',
        title: {
          zh: '增量扩展管道、本体或动作草稿',
          en: 'Incremental Pipeline, Schema & Action Draft'
        },
        prompt: {
          zh: '请按「先检视、再暂存」流程操作：管道变更先调用 workspace_pipeline_list 与 workspace_pipeline_inspect，再用 workspace_pipeline_propose（save-as 传纯草稿名如 draft 或 *.pipeline.draft.json）；概念与映射变更先调用 workspace_ontology_inspect，再用 workspace_ontology_propose（ops[] 与纯草稿标签 save-as）；函数、动作与测试集变更先调用 workspace_function_action_inspect，再用 workspace_function_action_propose（纯草稿标签 save-as）；旧版 ZIP 级修改才使用 workspace_edit_model 或 workspace_draft_action（save-as 为新 .zip）。',
          en: 'Follow inspect-then-propose order: for pipelines, call workspace_pipeline_list and workspace_pipeline_inspect then workspace_pipeline_propose (save-as bare slug like draft or *.pipeline.draft.json); for ontology and mappings, call workspace_ontology_inspect then workspace_ontology_propose (ops[] and plain save-as label); for functions, actions, and test suites, call workspace_function_action_inspect then workspace_function_action_propose (plain save-as label); use workspace_edit_model or workspace_draft_action only for legacy .zip archive drafts.'
        }
      },
      {
        id: 'evolution-preflight',
        title: {
          zh: '已发布动作目录核查与离线草稿检查',
          en: 'Action Catalog, Preflight & Offline Drafts'
        },
        prompt: {
          zh: '若当前 MCP 会话已通过 --endpoint 连接在线动作服务，请调用 workspace_catalog、workspace_suggest 与 workspace_preflight 生成待人工确认的预检摘要；若未连接在线端点，请改用离线工具 workspace_function_action_inspect(view="summary"|"functions"|"actions"|"test_suites") 与 workspace_ontology_inspect 核查已暂存的函数、动作契约与并发策略。',
          en: 'If this MCP session is attached to a live Action service via --endpoint, call workspace_catalog, workspace_suggest, and workspace_preflight to prepare a non-mutating summary for operator confirmation; when no live endpoint is attached, call workspace_function_action_inspect(view="summary"|"functions"|"actions"|"test_suites") and workspace_ontology_inspect to inspect offline functions, action contracts, and concurrency policies.'
        }
      }
    ]
  }
] as const
