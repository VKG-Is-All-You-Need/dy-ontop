export type FunctionKind = 'DERIVED_PROPERTY' | 'PRECONDITION_GUARD'
export type PushdownMode = 'AUTO' | 'MEMORY_ONLY'
export type UpdateConcurrencyMode =
  | 'KEY_AND_ROW_VERSION'
  | 'KEY_AND_MODIFIED_ORIGINALS'
  | 'KEY_ONLY'

export type FunctionInputBinding = {
  sourceKind: 'PROPERTY_IRI' | 'ACTION_PARAM'
  sourceRef: string
  datatype?: string
}

export type OntologyFunctionItem = {
  id: string
  kind: FunctionKind
  targetClassIri: string
  outputPropertyIri?: string
  returnDatatype: string
  inputs: Record<string, FunctionInputBinding>
  expression: string
  pushdownMode: PushdownMode
  violationCode?: string
  messageTemplate?: string
  label?: string
  description?: string
  sqlPushdownSupported?: boolean
  sqlPushdownPostgres?: string
  sqlPushdownDuckDb?: string
  sparqlBindSupported?: boolean
  sparqlBindPreview?: string
}

export type ActionColumnLockRow = {
  column: string
  propertyIri?: string
  datatypeIri?: string
  jdbcType?: string
  inputParam?: string
  updatable: boolean
  originalLocked: boolean
  nullSafe: boolean
  required?: boolean
  derivedParam: string
  versionIncrement?: boolean
  isKey?: boolean
  isTenant?: boolean
  isVersion?: boolean
  maxLength?: number
}

export type ActionParameterItem = {
  name: string
  datatype: string
  required: boolean
}

export type ActionContractItem = {
  actionIri: string
  actionVersion: string
  targetClassIri: string
  targetMode: string
  concurrencyMode: UpdateConcurrencyMode
  weakConcurrency: boolean
  dialect: string
  dataSource: string
  table: string
  targetRelation?: string
  tenantColumn?: string
  keyColumn?: string
  versionColumn?: string
  tenantPredicate?: string
  keyPredicate?: string
  versionPredicate?: string
  keyParameter?: string
  versionParameter?: string
  policyIri?: string
  allowedRoles?: string[]
  visualEditable?: boolean
  sqlPreview: string
  functionGuards: string[]
  expectedOriginals: Record<string, string>
  parameters: ActionParameterItem[]
  columns: ActionColumnLockRow[]
}

export type VisualActionSpecPayload = {
  actionIri: string
  actionVersion: string
  dataSource: string
  dialect: string
  targetClassIri: string
  targetRelation: string
  tenantColumn: string
  tenantPredicate?: string
  keyColumn: string
  keyPredicate?: string
  keyParameter?: string
  concurrencyMode: UpdateConcurrencyMode
  versionColumn?: string
  versionPredicate?: string
  versionParameter?: string
  policyIri?: string
  allowedRoles: string[]
  functionGuards: string[]
  columns: {
    column: string
    propertyIri?: string
    datatypeIri?: string
    updatable: boolean
    originalLock: boolean
    required: boolean
    inputParam?: string
    derivedParam?: string
    maxLength?: number
  }[]
}

export type FixtureColumnSpec = {
  name: string
  sqlType: string
  primaryKey: boolean
}

export type ActionTestCaseSpec = {
  id: string
  label: string
  targetIri: string
  tenantId: string
  actorId: string
  roles: string[]
  inputs: Record<string, string>
  inputDatatypes?: Record<string, string>
  seedSql?: string[]
  seedRows?: Record<string, string | null>[]
  concurrentMutationSql?: string
  concurrentRowPatch?: Record<string, string | null>
  expectedOutcome:
    | 'HAPPY_PATH'
    | 'FUNCTION_GUARD_REJECT'
    | 'SPARQL_GUARD_REJECT'
    | 'NULL_ORIGINAL_MATCH'
    | 'CONCURRENT_MODIFICATION_CONFLICT'
    | 'SHACL_VIOLATION'
  expectedViolationCode: string
  expectedConflictColumns: string[]
}

export type ActionTestSuiteItem = {
  schemaVersion: number
  id: string
  actionIri: string
  actionVersion: string
  dataSource: string
  targetTable?: string
  fixtureColumns?: FixtureColumnSpec[]
  fixtureSchemaSql?: string[]
  cases: ActionTestCaseSpec[]
}

export type ActionSuiteCaseResult = {
  id: string
  label: string
  passed: boolean
  zeroResidue: boolean
  expectedOutcome: string
  actualOutcome: string
  concurrencyMode: string
  errorCode: string
  message: string
  conflictColumns?: string[]
  dryRun?: {
    computedFields?: Record<string, string | null>
    resolvedOriginals?: Record<string, string | null>
    affectedRowsByStep?: Record<string, number>
    guardFailures?: { code: string; message: string }[]
    shaclViolations?: string[]
    rolledBack?: boolean
  }
}

export type ActionSuiteResult = {
  ok: boolean
  suiteId: string
  actionIri?: string
  allPassed: boolean
  passedCount: number
  failedCount: number
  totalCount: number
  message?: string
  cases: ActionSuiteCaseResult[]
}

export type ActionSuiteRunReport = {
  ok: boolean
  message?: string
  allPassed: boolean
  passedCount: number
  failedCount: number
  suiteCount: number
  suites: ActionSuiteResult[]
}

export type ActionsScenePayload = {
  ok: boolean
  message?: string
  hasDraft: boolean
  topology: 'FILES' | 'ZIP' | 'UNBOUND'
  workspaceZip?: string
  draftRevision: string
  baseConflict: boolean
  baseDigests: Record<string, string>
  modifiedRoles: string[]
  functionsError?: string
  actionsError?: string
  functionsText: string
  actionsTtl: string
  writesYaml: string
  shapesText: string
  functions: OntologyFunctionItem[]
  actions: ActionContractItem[]
  testSuites: ActionTestSuiteItem[]
}

export type FunctionEvalPayload = {
  ok: boolean
  message?: string
  functionId?: string
  kind?: FunctionKind
  result?: string | boolean | null
  resultDatatype?: string
  passed?: boolean
  violationCode?: string
  renderedMessage?: string
  sqlPushdownSupported?: boolean
  sqlPushdownPostgres?: string
  sqlPushdownDuckDb?: string
  sparqlBindSupported?: boolean
  sparqlBindPreview?: string
}

export type DiffRoleEntry = {
  original: string
  modified: string
  changed: boolean
}

export type ActionsDiffPayload = {
  ok: boolean
  message?: string
  hasDraft: boolean
  topology: 'FILES' | 'ZIP' | 'UNBOUND'
  draftRevision: string
  functions: DiffRoleEntry
  definitions: DiffRoleEntry
  writes: DiffRoleEntry
  shapes: DiffRoleEntry
}

export const ACTION_XSD_DATATYPES: readonly { label: string; value: string }[] = [
  { label: 'xsd:string', value: 'http://www.w3.org/2001/XMLSchema#string' },
  { label: 'xsd:decimal', value: 'http://www.w3.org/2001/XMLSchema#decimal' },
  { label: 'xsd:integer', value: 'http://www.w3.org/2001/XMLSchema#integer' },
  { label: 'xsd:boolean', value: 'http://www.w3.org/2001/XMLSchema#boolean' },
  { label: 'xsd:date', value: 'http://www.w3.org/2001/XMLSchema#date' },
  { label: 'xsd:dateTime', value: 'http://www.w3.org/2001/XMLSchema#dateTime' }
]

export function shortIriName(iri: string): string {
  const hash = iri.lastIndexOf('#')
  const slash = iri.lastIndexOf('/')
  const idx = Math.max(hash, slash)
  return idx >= 0 && idx < iri.length - 1 ? iri.slice(idx + 1) : iri
}

export function concurrencyBadgeText(mode: UpdateConcurrencyMode, chinese: boolean): string {
  if (mode === 'KEY_AND_MODIFIED_ORIGINALS') {
    return chinese ? '键 + 改前原值' : 'Key + Originals'
  }
  if (mode === 'KEY_AND_ROW_VERSION') {
    return chinese ? '键 + 行版本' : 'Key + Version'
  }
  return chinese ? '仅主键 (弱锁)' : 'Key Only (Weak)'
}

export function defaultSampleInputsForFunction(fn: OntologyFunctionItem): Record<string, string> {
  const out: Record<string, string> = {}
  for (const [varName, binding] of Object.entries(fn.inputs ?? {})) {
    const dt = binding.datatype ?? ''
    if (varName.toLowerCase().includes('temp')) out[varName] = '95.5'
    else if (varName.toLowerCase().includes('status')) out[varName] = 'READY'
    else if (varName.toLowerCase().includes('id')) out[varName] = 'P-17'
    else if (dt.endsWith('#decimal') || dt.endsWith('#integer')) out[varName] = '10'
    else if (dt.endsWith('#boolean')) out[varName] = 'true'
    else out[varName] = 'sample'
  }
  return out
}
