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
  zh: '聊天与终端中的智能体通过内置 dyontop 工作区工具执行模式检视、SPARQL/SQL 改写验证、文档事实抽取与草稿校验；正式工作区替换与业务动作执行始终由操作者在动态本体工作台中确认生效。',
  en: 'Agents in chat and terminal sessions use the built-in dyontop workspace tools for schema inspection, SPARQL/SQL validation, document fact extraction, and draft staging, while workspace replacement and business Action execution require explicit operator confirmation in the workbench.'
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
          zh: '请调用当前项目的 dyontop 工作区工具读取工作区概览与本体模式定义，梳理已建模的对象类型、数据属性与对象关系拓扑；若已绑定关系数据源，请一并列出底层物理表与主键结构。',
          en: 'Use the dyontop workspace tools in this project to inspect workspace metadata and the ontology schema, summarize modeled object types, data properties, and relationship topology, and list underlying relational tables and primary keys if a JDBC source is configured.'
        }
      },
      {
        id: 'inspection-validate',
        title: {
          zh: '本体与映射一致性校验',
          en: 'Ontology & Mapping Validation'
        },
        prompt: {
          zh: '请使用 dyontop 工作区校验工具检查当前本体模型、映射规则与动作草稿的一致性，核查类定义域、值域、属性引用及复合 IRI 标识符模板是否存在冲突或缺失声明。',
          en: 'Validate the current ontology model, mapping definitions, and action drafts with the dyontop workspace validation tool, checking class domains, ranges, property references, and composite IRI templates for conflicts or missing declarations.'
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
          zh: '请使用 dyontop 工作区图谱与对象工具检索当前虚拟知识图谱中的代表性业务对象实例，查看其完整属性与上下游邻接关系，并结合项目内的 .rq 查询脚本执行一次关联查询核验。',
          en: 'Use the dyontop workspace graph and object tools to list representative business object instances in the virtual knowledge graph, inspect their properties and incoming/outgoing links, and run a join query aligned with the .rq scripts in this project.'
        }
      },
      {
        id: 'sparql-plan',
        title: {
          zh: 'SPARQL 下推与 SQL 改写计划',
          en: 'SPARQL Query & SQL Plan'
        },
        prompt: {
          zh: '请围绕当前本体的核心对象类型与关联属性编写一条只读 SPARQL 查询，调用 dyontop 工作区工具同时获取查询结果与 Ontop 生成的 SQL 改写计划，并说明概念层属性如何映射到底层表连接或事实快照。',
          en: 'Write a read-only SPARQL query joining core object types and link properties in the active ontology, run both the query execution and Ontop SQL reformulation plan tools, and explain how conceptual properties map to underlying table joins or fact snapshots.'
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
          zh: '请调用 dyontop 导入预览工具扫描当前项目目录中的本体文件、RDF 事实、查询脚本与技术文档，说明各文件的角色分工；如需更新组装，请通过 save-as 生成新的工作区草稿压缩包，保留现有正式工作区文件不被覆盖。',
          en: "Run the dyontop import preview tool to scan ontology files, RDF facts, query scripts, and technical documents in this project directory, summarize each file's role, and stage any updated package as a new workspace draft archive via save-as without overwriting the active archive."
        }
      },
      {
        id: 'ingestion-documents',
        title: {
          zh: 'PDF / Word 文档候选事实抽取',
          en: 'Document Fact Extraction & Quotes'
        },
        prompt: {
          zh: '请使用 dyontop 文档审阅工具分析当前工作区已纳入的 PDF 或 Word 技术文档，对照本体对象类型与关系属性抽取候选实体及关联事实，逐条列出文件名、页码或段落定位与原文引用，供在工作台中人工勾选确认入图。',
          en: 'Use the dyontop document review tool to analyze PDF or Word documents included in the workspace against the ontology object and link types, listing candidate entities and relational facts with source filenames, page/section locations, and verbatim quotes ready for human confirmation in the workbench.'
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
      zh: '在独立草稿快照中增量扩展对象类、关系与状态流转动作定义，或对已连接的动作服务执行无写入前置预检，正式执行须经人工二次确认。',
      en: 'Extend object classes, relationships, and status-transition action drafts in staged snapshots, or run non-mutating preflight checks against a connected Action service prior to operator confirmation.'
    },
    prompts: [
      {
        id: 'evolution-draft',
        title: {
          zh: '增量扩展本体模型或动作草稿',
          en: 'Incremental Schema & Action Draft'
        },
        prompt: {
          zh: '我准备基于现有业务场景增量扩展新的对象类型、关系属性或基于物理表主键的状态流转动作草稿。请先读取当前本体模式与表结构，使用 dyontop 建模或动作草拟工具将变更输出至新的草稿压缩包并完成一致性校验，不要直接修改当前正式工作区。',
          en: 'Inspect the current ontology schema and table keys, then use the dyontop model-editing or action-drafting tools to stage new object types, relationships, or status-transition action drafts into a separate archive via save-as and validate consistency without mutating the active workspace.'
        }
      },
      {
        id: 'evolution-preflight',
        title: {
          zh: '已发布动作目录核查与安全预检',
          en: 'Action Catalog & Preflight Check'
        },
        prompt: {
          zh: '若当前已启动并连接动作服务，请读取已发布的动作类型目录与参数约束，针对指定业务对象查询可用动作建议并执行一次无副作用的动作预检（preflight），输出待人工在工作台二次确认的审查摘要；若尚未连接动作服务，请先说明当前工作区包含的动作配置情况。',
          en: 'If an Action service is connected, inspect the published action catalog and parameter constraints, check eligible action suggestions for a target object, and run a non-mutating preflight check summarizing what requires operator confirmation in the workbench; otherwise summarize the action definitions configured in the workspace.'
        }
      }
    ]
  }
] as const
