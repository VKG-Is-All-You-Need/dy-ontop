import { useEffect, useMemo, useState } from 'react'
import { CheckCircle2, Plug, TriangleAlert } from 'lucide-react'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue
} from '@/components/ui/select'
import { Switch } from '@/components/ui/switch'
import type { Request } from '../OntologyWorkspace'
import { ProjectFilePicker } from './ProjectFilePicker'

export type JdbcDialectId =
  | 'duckdb'
  | 'postgresql'
  | 'mysql'
  | 'mariadb'
  | 'sqlserver'
  | 'h2'
  | 'custom'

export type JdbcFormValue = {
  jdbcUrl: string
  driver: string
  username: string
  extraProperties: Record<string, string>
}

const DIALECT_META: Record<
  Exclude<JdbcDialectId, 'custom'>,
  { label: string; driver: string; defaultPort: string }
> = {
  duckdb: { label: 'DuckDB', driver: 'org.duckdb.DuckDBDriver', defaultPort: '' },
  postgresql: { label: 'PostgreSQL', driver: 'org.postgresql.Driver', defaultPort: '5432' },
  mysql: { label: 'MySQL', driver: 'com.mysql.cj.jdbc.Driver', defaultPort: '3306' },
  mariadb: { label: 'MariaDB', driver: 'org.mariadb.jdbc.Driver', defaultPort: '3306' },
  sqlserver: { label: 'SQL Server', driver: 'com.microsoft.sqlserver.jdbc.SQLServerDriver', defaultPort: '1433' },
  h2: { label: 'H2', driver: 'org.h2.Driver', defaultPort: '' }
}

export function detectJdbcDialect(url: string): JdbcDialectId {
  const low = (url || '').trim().toLowerCase()
  if (low.startsWith('jdbc:duckdb:')) return 'duckdb'
  if (low.startsWith('jdbc:postgresql:')) return 'postgresql'
  if (low.startsWith('jdbc:mysql:')) return 'mysql'
  if (low.startsWith('jdbc:mariadb:')) return 'mariadb'
  if (low.startsWith('jdbc:sqlserver:')) return 'sqlserver'
  if (low.startsWith('jdbc:h2:')) return 'h2'
  return low ? 'custom' : 'postgresql'
}

function parseServerUrl(dialect: JdbcDialectId, url: string): {
  host: string
  port: string
  database: string
  params: string
} {
  if (dialect === 'sqlserver') {
    const m = /^jdbc:sqlserver:\/\/([^:;/?]+)(?::(\d+))?(?:;databaseName=([^;]+))?(.*)$/i.exec(url || '')
    return {
      host: m?.[1] || 'localhost',
      port: m?.[2] || '1433',
      database: m?.[3] || 'app',
      params: m?.[4]?.replace(/^;/, '') || ''
    }
  }
  const m = /^jdbc:[a-z]+:\/\/([^:/?]+)(?::(\d+))?\/([^?]*)(?:\?(.*))?$/i.exec(url || '')
  const fallbackPort =
    dialect === 'mysql' || dialect === 'mariadb' ? '3306' : dialect === 'postgresql' ? '5432' : ''
  return {
    host: m?.[1] || 'localhost',
    port: m?.[2] || fallbackPort,
    database: m?.[3] || 'app',
    params: m?.[4] || ''
  }
}

function buildServerUrl(
  dialect: JdbcDialectId,
  host: string,
  port: string,
  database: string,
  params: string
): string {
  const cleanHost = host.trim() || 'localhost'
  const cleanDb = database.trim() || 'app'
  const cleanParams = params.trim().replace(/^[?;]+/, '')
  if (dialect === 'sqlserver') {
    return `jdbc:sqlserver://${cleanHost}${port ? `:${port}` : ''};databaseName=${cleanDb}${cleanParams ? `;${cleanParams}` : ''}`
  }
  const proto = dialect === 'custom' ? 'postgresql' : dialect
  return `jdbc:${proto}://${cleanHost}${port ? `:${port}` : ''}/${cleanDb}${cleanParams ? `?${cleanParams}` : ''}`
}

export function parseJdbcPropertiesText(text: string): JdbcFormValue {
  const extra: Record<string, string> = {}
  let jdbcUrl = ''
  let driver = ''
  let username = ''
  for (const rawLine of (text || '').split(/\r?\n/)) {
    const line = rawLine.trim()
    if (!line || line.startsWith('#') || line.startsWith('!')) continue
    const sep = line.search(/[=:]/)
    if (sep < 0) continue
    const key = line.slice(0, sep).trim()
    const val = line.slice(sep + 1).trim().replace(/\\:/g, ':').replace(/\\=/g, '=')
    if (key === 'jdbc.url') jdbcUrl = val
    else if (key === 'jdbc.driver') driver = val
    else if (key === 'jdbc.user') username = val
    else if (key === 'jdbc.password') continue
    else extra[key] = val
  }
  return { jdbcUrl, driver, username, extraProperties: extra }
}

export function serializeJdbcPropertiesText(value: JdbcFormValue): string {
  const lines: string[] = []
  if (value.jdbcUrl) lines.push(`jdbc.url=${value.jdbcUrl}`)
  if (value.driver) lines.push(`jdbc.driver=${value.driver}`)
  if (value.username) lines.push(`jdbc.user=${value.username}`)
  for (const [k, v] of Object.entries(value.extraProperties)) {
    if (k && k !== 'jdbc.password') lines.push(`${k}=${v}`)
  }
  return lines.join('\n') + (lines.length ? '\n' : '')
}

export function JdbcConnectionForm({
  projectId,
  request,
  value,
  onChange,
  chinese,
  secretAlias = 'project-jdbc',
  sourceIdForProbe,
  onPasswordSaved,
  disabled = false,
  dataTestId
}: {
  projectId: string
  request: Request
  value: JdbcFormValue
  onChange: (next: JdbcFormValue) => void
  chinese: boolean
  secretAlias?: string
  sourceIdForProbe?: string
  onPasswordSaved?: () => void
  disabled?: boolean
  dataTestId?: string
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const dialect = useMemo(() => detectJdbcDialect(value.jdbcUrl), [value.jdbcUrl])
  const [password, setPassword] = useState('')
  const [pwdStatus, setPwdStatus] = useState('')
  const [probeBusy, setProbeBusy] = useState(false)
  const [probeResult, setProbeResult] = useState<{ ok: boolean; message: string } | null>(null)

  const serverFields = useMemo(() => parseServerUrl(dialect, value.jdbcUrl), [dialect, value.jdbcUrl])
  const duckFile = useMemo(() => {
    if (dialect === 'duckdb') {
      const rest = (value.jdbcUrl || '').replace(/^jdbc:duckdb:/i, '').split('?')[0]
      return rest === ':memory:' ? '' : rest
    }
    if (dialect === 'h2') {
      return (value.jdbcUrl || '').replace(/^jdbc:h2:(?:file:)?/i, '').split(';')[0]
    }
    return ''
  }, [dialect, value.jdbcUrl])
  const isMemory = dialect === 'duckdb' && /^jdbc:duckdb::memory:/i.test(value.jdbcUrl || '')

  useEffect(() => {
    setProbeResult(null)
  }, [value.jdbcUrl, value.username])

  const handleDialectChange = (nextDialect: JdbcDialectId): void => {
    if (nextDialect === 'custom') {
      onChange({ ...value })
      return
    }
    const meta = DIALECT_META[nextDialect]
    let nextUrl = value.jdbcUrl
    if (nextDialect === 'duckdb') {
      nextUrl = 'jdbc:duckdb::memory:'
    } else if (nextDialect === 'h2') {
      nextUrl = 'jdbc:h2:mem:studio'
    } else {
      nextUrl = buildServerUrl(nextDialect, 'localhost', meta.defaultPort, 'app', '')
    }
    onChange({
      ...value,
      jdbcUrl: nextUrl,
      driver: meta.driver
    })
  }

  const saveSessionPassword = async (rawPwd: string): Promise<void> => {
    setPassword(rawPwd)
    if (secretAlias === 'project-jdbc') {
      const res = (await request('database-password', { projectId, password: rawPwd })) as { ok?: boolean }
      if (res.ok) {
        setPwdStatus(t('Stored in session memory only', '仅保存在当前会话内存'))
        onPasswordSaved?.()
      }
    } else {
      const res = (await request('source-secret', { projectId, alias: secretAlias, secret: rawPwd })) as {
        ok?: boolean
      }
      if (res.ok) {
        setPwdStatus(t(`Bound to session:${secretAlias}`, `已绑定会话凭据 session:${secretAlias}`))
        onPasswordSaved?.()
      }
    }
  }

  const runProbe = async (): Promise<void> => {
    setProbeBusy(true)
    setProbeResult(null)
    try {
      if (sourceIdForProbe) {
        const res = (await request('source-probe', { projectId, sourceId: sourceIdForProbe })) as {
          ok?: boolean
          tables?: unknown[]
          tableCount?: number
          message?: string
        }
        if (res.ok) {
          const count = res.tableCount ?? (Array.isArray(res.tables) ? res.tables.length : 0)
          setProbeResult({
            ok: true,
            message: t(`Connected (${count} tables)`, `连接成功（${count} 张表）`)
          })
        } else {
          setProbeResult({ ok: false, message: res.message || t('Connection failed', '连接失败') })
        }
      } else {
        const res = (await request('graph', { projectId })) as { ok?: boolean; message?: string }
        setProbeResult({
          ok: Boolean(res.ok),
          message: res.ok
            ? t('Connection validated via ontology graph', '已通过本体图谱验证连接')
            : res.message || t('Connection check failed', '连接检查失败')
        })
      }
    } finally {
      setProbeBusy(false)
    }
  }

  return (
    <div className="space-y-3 rounded-md border bg-muted/20 p-3" data-jdbc-connection-form={dataTestId || 'default'}>
      <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
        <div className="space-y-1">
          <label className="text-[11px] font-medium text-muted-foreground">
            {t('Database Dialect', '数据库类型')}
          </label>
          <Select value={dialect} onValueChange={v => handleDialectChange(v as JdbcDialectId)} disabled={disabled}>
            <SelectTrigger className="h-8 text-xs">
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              {Object.entries(DIALECT_META).map(([id, meta]) => (
                <SelectItem key={id} value={id}>
                  {meta.label}
                </SelectItem>
              ))}
              <SelectItem value="custom">{t('Custom JDBC URL', '自定义 JDBC URL')}</SelectItem>
            </SelectContent>
          </Select>
        </div>

        <div className="space-y-1">
          <label className="text-[11px] font-medium text-muted-foreground">
            {t('JDBC Driver', 'JDBC 驱动类')}
          </label>
          <Input
            value={value.driver}
            onChange={e => onChange({ ...value, driver: e.target.value })}
            placeholder="org.postgresql.Driver"
            className="h-8 font-mono text-xs"
            disabled={disabled}
          />
        </div>
      </div>

      {dialect === 'duckdb' || dialect === 'h2' ? (
        <div className="space-y-2">
          {dialect === 'duckdb' ? (
            <div className="flex items-center justify-between text-xs">
              <span>{t('In-memory database (:memory:)', '使用内存数据库 (:memory:)')}</span>
              <Switch
                checked={isMemory}
                disabled={disabled}
                onCheckedChange={checked =>
                  onChange({
                    ...value,
                    jdbcUrl: checked ? 'jdbc:duckdb::memory:' : `jdbc:duckdb:${duckFile || 'data.duckdb'}`,
                    driver: DIALECT_META.duckdb.driver
                  })
                }
              />
            </div>
          ) : null}
          {!isMemory ? (
            <div className="space-y-1">
              <label className="text-[11px] font-medium text-muted-foreground">
                {t('Database File', '数据库文件')}
              </label>
              <ProjectFilePicker
                projectId={projectId}
                request={request}
                value={duckFile}
                chinese={chinese}
                role="databases"
                extensions={['.duckdb', '.db', '.sqlite']}
                disabled={disabled}
                compact
                placeholder="data/analytics.duckdb"
                onChange={rel =>
                  onChange({
                    ...value,
                    jdbcUrl: dialect === 'duckdb' ? `jdbc:duckdb:${rel || ':memory:'}` : `jdbc:h2:file:${rel}`,
                    driver: DIALECT_META[dialect].driver
                  })
                }
              />
            </div>
          ) : null}
        </div>
      ) : null}

      {dialect !== 'duckdb' && dialect !== 'h2' && dialect !== 'custom' ? (
        <div className="grid grid-cols-1 gap-2 sm:grid-cols-4">
          <div className="space-y-1 sm:col-span-2">
            <label className="text-[11px] font-medium text-muted-foreground">{t('Host', '主机')}</label>
            <Input
              value={serverFields.host}
              disabled={disabled}
              className="h-8 font-mono text-xs"
              onChange={e =>
                onChange({
                  ...value,
                  jdbcUrl: buildServerUrl(dialect, e.target.value, serverFields.port, serverFields.database, serverFields.params)
                })
              }
            />
          </div>
          <div className="space-y-1">
            <label className="text-[11px] font-medium text-muted-foreground">{t('Port', '端口')}</label>
            <Input
              value={serverFields.port}
              disabled={disabled}
              className="h-8 font-mono text-xs"
              onChange={e =>
                onChange({
                  ...value,
                  jdbcUrl: buildServerUrl(dialect, serverFields.host, e.target.value, serverFields.database, serverFields.params)
                })
              }
            />
          </div>
          <div className="space-y-1">
            <label className="text-[11px] font-medium text-muted-foreground">{t('Database', '数据库名')}</label>
            <Input
              value={serverFields.database}
              disabled={disabled}
              className="h-8 font-mono text-xs"
              onChange={e =>
                onChange({
                  ...value,
                  jdbcUrl: buildServerUrl(dialect, serverFields.host, serverFields.port, e.target.value, serverFields.params)
                })
              }
            />
          </div>
          <div className="space-y-1 sm:col-span-4">
            <label className="text-[11px] font-medium text-muted-foreground">
              {t('Connection Parameters (SSL / Schema)', '连接参数（SSL / Schema）')}
            </label>
            <Input
              value={serverFields.params}
              disabled={disabled}
              placeholder={dialect === 'postgresql' ? 'sslmode=require' : ''}
              className="h-8 font-mono text-xs"
              onChange={e =>
                onChange({
                  ...value,
                  jdbcUrl: buildServerUrl(dialect, serverFields.host, serverFields.port, serverFields.database, e.target.value)
                })
              }
            />
          </div>
        </div>
      ) : null}

      {dialect === 'custom' ? (
        <div className="space-y-1">
          <label className="text-[11px] font-medium text-muted-foreground">JDBC URL</label>
          <Input
            value={value.jdbcUrl}
            disabled={disabled}
            onChange={e => onChange({ ...value, jdbcUrl: e.target.value })}
            placeholder="jdbc:postgresql://host:5432/db"
            className="h-8 font-mono text-xs"
          />
        </div>
      ) : (
        <div className="flex items-center gap-1.5 text-[11px] text-muted-foreground">
          <span>URL:</span>
          <Badge variant="outline" className="max-w-full truncate font-mono text-[10px]">
            {value.jdbcUrl || '—'}
          </Badge>
        </div>
      )}

      <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
        <div className="space-y-1">
          <label className="text-[11px] font-medium text-muted-foreground">{t('Username', '用户名')}</label>
          <Input
            value={value.username}
            disabled={disabled}
            onChange={e => onChange({ ...value, username: e.target.value })}
            placeholder="ontop_reader"
            className="h-8 text-xs"
          />
        </div>
        <div className="space-y-1">
          <label className="text-[11px] font-medium text-muted-foreground">
            {t('Session Password (never saved to disk)', '会话密码（不写入磁盘/ZIP）')}
          </label>
          <div className="flex items-center gap-1.5">
            <Input
              type="password"
              value={password}
              disabled={disabled}
              onChange={e => setPassword(e.target.value)}
              onBlur={() => {
                if (password) saveSessionPassword(password).catch(() => {})
              }}
              placeholder="••••••••"
              className="h-8 text-xs"
            />
            <Button
              type="button"
              size="sm"
              variant="outline"
              disabled={disabled || !password}
              onClick={() => saveSessionPassword(password).catch(() => {})}
            >
              {t('Apply', '应用')}
            </Button>
          </div>
          {pwdStatus ? <p className="text-[10px] text-muted-foreground">{pwdStatus}</p> : null}
        </div>
      </div>

      <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
        <Button type="button" size="sm" variant="outline" disabled={disabled || probeBusy} onClick={() => runProbe().catch(() => {})}>
          <Plug className="mr-1.5 size-3.5" />
          {probeBusy ? t('Testing…', '测试中…') : t('Test Connection', '测试连接')}
        </Button>
        {probeResult ? (
          <span
            className={`flex items-center gap-1 text-xs ${probeResult.ok ? 'text-emerald-600 dark:text-emerald-400' : 'text-destructive'}`}
          >
            {probeResult.ok ? <CheckCircle2 className="size-3.5" /> : <TriangleAlert className="size-3.5" />}
            {probeResult.message}
          </span>
        ) : null}
      </div>
    </div>
  )
}
