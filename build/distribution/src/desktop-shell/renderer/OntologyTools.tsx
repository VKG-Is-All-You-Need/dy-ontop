import { useCallback, useEffect, useRef, useState } from 'react'
import Editor from '@monaco-editor/react'
import { Braces, FolderOpen, Network, Play, Square } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select'
import { useMonacoTheme } from '@/lib/editor/appearance/use-monaco-theme'
import '@/lib/editor/monaco/monaco-setup'
import type { Request, Result } from './OntologyWorkspace'
const starterQuery = 'SELECT ?object ?type WHERE {\n  ?object a ?type .\n}\nLIMIT 25'

export function QueryPanel({ request, chinese }: { request: Request; chinese: boolean }): React.JSX.Element {
  const t = (en: string, zh: string): string => chinese ? zh : en
  const theme = useMonacoTheme()
  const [query, setQuery] = useState(starterQuery)
  const queryEdited = useRef(false)
  useEffect(() => {
    let current = true
    void request('read-config-file', { role: 'query' }).then(result => {
      if (current && !queryEdited.current && result.ok && result.content?.trim()) setQuery(result.content)
    })
    return () => { current = false }
  }, [request])
  const [result, setResult] = useState<Result>()
  const [busy, setBusy] = useState(false)
  const running = useRef(false)
  const run = async (operation: 'query' | 'plan'): Promise<void> => {
    if (running.current) return
    running.current = true
    setBusy(true)
    try {
      setResult(await request(operation, { query }))
    } finally {
      setBusy(false)
      running.current = false
    }
  }
  const runCurrent = useRef(run)
  runCurrent.current = run

  return (
    <div className="flex min-h-full flex-col gap-4 p-4 sm:p-6">
      <section className="overflow-hidden rounded-xl border border-border bg-card">
        <div className="flex flex-wrap items-center gap-2 border-b border-border px-3 py-2">
          <h3 className="mr-auto text-sm font-semibold">{t('SPARQL editor', 'SPARQL 编辑器')}</h3>
          <Button variant="outline" disabled={busy} onClick={() => void run('plan')}><Braces size={15} />{t('SQL plan', 'SQL 计划')}</Button>
          <Button disabled={busy} onClick={() => void run('query')}><Play size={15} />{t('Run query', '运行查询')}</Button>
        </div>
        <Editor height="180px" language="sparql" theme={theme} value={query}
          onChange={value => { queryEdited.current = true; setQuery(value ?? '') }}
          onMount={(editor, monaco) => editor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.Enter, () => void runCurrent.current('query'))}
          options={{ ariaLabel: t('SPARQL query text', 'SPARQL 查询文本'), minimap: { enabled: false },
            padding: { top: 12, bottom: 12 }, wordWrap: 'on', scrollBeyondLastLine: false, automaticLayout: true }}
        />
      </section>
      <section className="min-h-40 overflow-hidden rounded-xl border border-border bg-card" aria-label={t('Query result', '查询结果')}>
        <div className="flex items-center justify-between border-b border-border px-4 py-2.5">
          <h3 className="text-sm font-semibold">{t('Result', '结果')}</h3>
          {busy && <span role="status" className="text-xs text-muted-foreground">{t('Running on Ontop…', 'Ontop 正在运行…')}</span>}
          {result?.rows && <span className="text-xs text-muted-foreground">{result.rows.length}{result.truncated ? '+' : ''} {t('rows', '行')}</span>}
        </div>
        {!result && !busy && <p className="p-4 text-sm text-muted-foreground">{t('Run a query to see its result here.', '运行查询后在这里查看结果。')}</p>}
        {result && !result.ok && <p role="alert" className="break-words p-4 text-sm text-destructive">{result.message ?? t('Ontop could not complete this request.', 'Ontop 无法完成本次请求。')}</p>}
        {result?.ok && result.kind === 'boolean' && <p role="status" className="p-4 font-mono text-sm">ASK · {String(result.value)}</p>}
        {result?.ok && result.plan && <pre className="max-h-96 overflow-auto p-4 text-xs leading-relaxed">{result.plan}</pre>}
        {result?.ok && result.columns && <div className="max-h-96 overflow-auto">
          <table className="w-full text-left text-sm">
            <thead className="sticky top-0 bg-muted text-xs text-muted-foreground">
              <tr>{result.columns.map(column => <th key={column} className="px-4 py-2 font-medium">{column}</th>)}</tr>
            </thead>
            <tbody>
              {result.rows?.map((row, index) => <tr key={index} className="border-b border-border/65 last:border-0 hover:bg-muted/60">
                {row.map((cell, column) => <td key={column} className="max-w-80 break-words px-4 py-2 align-top">{cell?.value}</td>)}
              </tr>)}
            </tbody>
          </table>
        </div>}
      </section>
    </div>
  )
}

export function ImportPanel({ request, chinese, onImported }: {
  request: Request; chinese: boolean; onImported: (result: Result) => void
}): React.JSX.Element {
  const t = (en: string, zh: string): string => chinese ? zh : en
  const primary: Record<string, string> = {
    ontology: t('Ontology', '本体'), mapping: t('Read mapping', '读取映射'),
    jdbc: t('Database connection', '数据库连接'), database: t('Database', '数据库'),
    definitions: t('Action definitions', '动作定义'), writes: t('Write mapping', '写入映射'),
    workflows: t('Workflows', '工作流'), server: t('Deployment', '部署配置'),
    data: t('Source files', '资料文件'), archive: t('Workspace', '工作区'), query: t('Query', '查询')
  }
  const [preview, setPreview] = useState<Result>()
  const [sources, setSources] = useState<Record<string, string>>({})
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState('')
  const [folderDialog, setFolderDialog] = useState(false)
  const [importDir, setImportDir] = useState('.')
  const [projectDirs, setProjectDirs] = useState<string[]>(['.'])
  const [saveDialog, setSaveDialog] = useState(false)
  const [outputPath, setOutputPath] = useState('workspace.zip')
  const nativeDialogs = window.dyontop?.nativeDialogs !== false

  async function inspect(selection?: Record<string, string>, chosenDir?: string): Promise<void> {
    if (!selection && !chosenDir && !nativeDialogs) {
      setFailure('')
      setFolderDialog(true)
      const listing = await request('list-project-files')
      if (listing.ok && listing.directories) setProjectDirs(listing.directories)
      return
    }
    setBusy(true)
    setFailure('')
    const input = selection ? { sources: selection } : chosenDir ? { importDir: chosenDir } : undefined
    const result = await request('preview-import', input)
    setBusy(false)
    if (result.ok && !result.canceled) {
      setFolderDialog(false)
      setPreview(result)
      setSources(selection ?? {})
    } else if (!result.ok) setFailure(result.message ?? t('Could not read the source folder.', '无法读取资料目录。'))
  }

  async function saveWorkspace(targetPath?: string): Promise<void> {
    setBusy(true)
    setFailure('')
    const result = await request('import-workspace', targetPath ? { sources, outputPath: targetPath } : { sources })
    setBusy(false)
    if (result.ok && !result.canceled) {
      setSaveDialog(false)
      onImported(result)
    } else if (!result.ok) setFailure(result.message ?? t('Could not save the workspace.', '无法保存工作区。'))
  }

  return (
    <section className="mx-auto max-w-3xl p-4 sm:p-6">
      <Card>
        <CardHeader>
          <CardTitle>{t('Import a workspace', '导入资料创建工作区')}</CardTitle>
          <CardDescription>{t('Choose a folder with ontology files, mappings, or documents. Review what Studio finds before saving.', '选择包含本体、映射或文档的文件夹。先核对识别结果，再保存工作区。')}</CardDescription>
        </CardHeader>
        <CardContent className="space-y-4">
          <Button variant="outline" disabled={busy} onClick={() => void inspect()}><FolderOpen size={15} />{t('Choose source folder', '选择资料文件夹')}</Button>
          {preview?.selected && <dl className="space-y-2 border-t border-border pt-3 text-sm">
            {Object.entries(preview.selected).map(([role, value]) => <div key={role} className="grid grid-cols-[minmax(6rem,1fr)_2fr] gap-3">
              <dt className="text-muted-foreground">{primary[role] ?? role}</dt>
              <dd className="break-words">{Array.isArray(value) ? value.join(', ') : value}</dd>
            </div>)}
          </dl>}
          {preview?.choose?.map(({ role, options }) => <div key={role} className="space-y-1">
            <p className="text-xs font-medium">{primary[role] ?? role}</p>
            <Select value={sources[role]} onValueChange={value => void inspect({ ...sources, [role]: value })} disabled={busy}>
              <SelectTrigger aria-label={primary[role] ?? role}><SelectValue placeholder={t('Choose a file', '请选择文件')} /></SelectTrigger>
              <SelectContent>{options.map(value => <SelectItem key={value} value={value}>{value}</SelectItem>)}</SelectContent>
            </Select>
          </div>)}
          {preview && !preview.ready && !preview.choose?.length && <p role="status" className="text-sm text-muted-foreground">{t('No recognized files in this folder.', '这个文件夹内没有识别到可导入的文件。')}</p>}
          {failure && <p role="alert" className="break-words text-sm text-destructive">{failure}</p>}
          {preview?.ready && <Button disabled={busy} onClick={() => {
            if (nativeDialogs) {
              void saveWorkspace()
            } else {
              setOutputPath('workspace.zip')
              setSaveDialog(true)
            }
          }}>{t('Save and open workspace', '保存并打开工作区')}</Button>}
        </CardContent>
      </Card>
      <Dialog open={folderDialog} onOpenChange={setFolderDialog}>
        <DialogContent className="sm:max-w-md">
          <DialogHeader>
            <DialogTitle>{t('Choose a source folder', '选择资料文件夹')}</DialogTitle>
            <DialogDescription>{t('Enter a project-relative directory or pick one below.', '输入项目内相对目录，或从下方列表选择。')}</DialogDescription>
          </DialogHeader>
          <form className="space-y-3" onSubmit={event => { event.preventDefault(); void inspect(undefined, importDir) }}>
            <Input value={importDir} onChange={event => setImportDir(event.target.value)}
              aria-label={t('Source folder path', '资料文件夹路径')} placeholder="." required />
            <div className="max-h-40 space-y-1 overflow-auto rounded-md border border-border p-1.5">
              {projectDirs.map(item => (
                <button key={item} type="button" onClick={() => setImportDir(item)}
                  className={`block w-full rounded px-2 py-1 text-left text-xs hover:bg-accent ${importDir === item ? 'bg-accent font-medium' : ''}`}>
                  {item}
                </button>
              ))}
            </div>
            <DialogFooter>
              <Button type="button" variant="outline" onClick={() => setFolderDialog(false)}>{t('Cancel', '取消')}</Button>
              <Button type="submit" disabled={busy || !importDir.trim()}>{t('Preview folder', '预览目录')}</Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
      <Dialog open={saveDialog} onOpenChange={setSaveDialog}>
        <DialogContent className="sm:max-w-md">
          <DialogHeader>
            <DialogTitle>{t('Save the workspace in this project', '在当前项目保存工作区')}</DialogTitle>
            <DialogDescription>{t('Enter a project-relative .zip filename to save and open.', '输入项目内相对 .zip 文件名以保存并打开。')}</DialogDescription>
          </DialogHeader>
          <form className="space-y-3" onSubmit={event => { event.preventDefault(); void saveWorkspace(outputPath) }}>
            <Input value={outputPath} onChange={event => setOutputPath(event.target.value)}
              aria-label={t('Output workspace ZIP path', '保存工作区 ZIP 路径')} placeholder="workspace.zip" required />
            <DialogFooter>
              <Button type="button" variant="outline" onClick={() => setSaveDialog(false)}>{t('Cancel', '取消')}</Button>
              <Button type="submit" disabled={busy || !outputPath.trim()}>{t('Save workspace', '保存工作区')}</Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
    </section>
  )
}

export function RuntimePanel({ request, chinese, onConnectionChange, onConfigure }: {
  request: Request; chinese: boolean; onConnectionChange: (connected: boolean) => void; onConfigure: () => void
}): React.JSX.Element {
  const t = (en: string, zh: string): string => chinese ? zh : en
  const [status, setStatus] = useState<Result>()
  const [busy, setBusy] = useState('')
  const [notice, setNotice] = useState<Result>()
  const [password, setPassword] = useState('')
  const [key, setKey] = useState('')
  const [token, setToken] = useState('')
  const update = useCallback(async () => {
    const current = await request('runtime-status')
    if (current.ok) setStatus(current)
  }, [request])

  useEffect(() => {
    void update()
    const timer = window.setInterval(() => void update(), 2000)
    return () => window.clearInterval(timer)
  }, [update])

  async function operate(operation: 'start-sparql' | 'stop-sparql' | 'start-actions' | 'stop-actions' | 'connect'): Promise<void> {
    setBusy(operation)
    setNotice(undefined)
    const input = operation === 'connect' ? { endpoint: status?.actionUrl, token } : operation === 'start-actions' ? { password, key } : undefined
    const result = await request(operation, input)
    if (!result.ok || operation === 'connect') setNotice(result)
    if (result.ok && operation === 'start-actions') {
      setPassword('')
      setKey('')
    }
    if (result.ok && operation === 'connect') {
      setToken('')
      onConnectionChange(true)
    }
    if (result.ok && operation === 'stop-actions' && !result.connected) onConnectionChange(false)
    await update()
    setBusy('')
  }

  return (
    <section className="grid items-start gap-4 p-4 sm:p-6 lg:grid-cols-2">
      <Card className="min-w-0">
        <CardHeader>
          <CardTitle className="flex items-center gap-2"><Network size={17} />{t('Ontop SPARQL endpoint', 'Ontop SPARQL 服务')}</CardTitle>
          <CardDescription>{t('Serve the current workspace on this computer.', '在本机启动当前工作区的 Ontop 查询服务。')}</CardDescription>
        </CardHeader>
        <CardContent className="space-y-3">
          {status?.sparql && <ServiceAddress label={t('SPARQL endpoint URL', 'SPARQL 服务地址')} address={`${status.sparql}/sparql`} />}
          {status?.sparql
            ? <Button variant="outline" disabled={!!busy} onClick={() => void operate('stop-sparql')}><Square size={15} />{t('Stop SPARQL endpoint', '停止 SPARQL 服务')}</Button>
            : <Button disabled={!status || !!busy} onClick={() => void operate('start-sparql')}><Play size={15} />{t('Start SPARQL endpoint', '启动 SPARQL 服务')}</Button>}
        </CardContent>
      </Card>
      <Card className="min-w-0">
        <CardHeader>
          <CardTitle className="flex items-center gap-2"><Play size={17} />{t('Dynamic ontology service', '动态本体服务')}</CardTitle>
          <CardDescription>{t('Start a configured deployment to serve published Actions and automations.', '加载部署配置并启动已发布的 Action 和自动化。')}</CardDescription>
        </CardHeader>
        <CardContent className="space-y-3">
          {status?.actionUrl ? <>
            <ServiceAddress label={t('Action service URL', 'Action 服务地址')} address={status.actionUrl} />
            <form className="space-y-2" onSubmit={event => { event.preventDefault(); void operate('connect') }}>
              <label className="block space-y-1 text-xs">{t('Access token', '访问令牌')}
                <Input type="password" autoComplete="off" required value={token} onChange={event => setToken(event.target.value)} />
              </label>
              <Button type="submit" disabled={!!busy}>{t('Use in this workspace', '在此工作区使用')}</Button>
            </form>
            <Button variant="outline" disabled={!!busy} onClick={() => void operate('stop-actions')}><Square size={15} />{t('Stop dynamic ontology', '停止动态本体')}</Button>
          </> : <>
            <Button variant="outline" disabled={!!busy} onClick={onConfigure}>
              <FolderOpen size={15} />{t('Edit deployment configuration', '编辑部署配置')}
            </Button>
            {status?.deployment && (
              <div className="space-y-3">
                <p className="break-words text-xs text-muted-foreground">{status.deployment}</p>
                <label className="block space-y-1 text-xs">{t('Database password', '数据库密码')}
                  <Input type="password" autoComplete="off" value={password} onChange={event => setPassword(event.target.value)} />
                </label>
                <details className="text-xs text-muted-foreground">
                  <summary className="cursor-pointer">{t('Use an existing deployment key', '使用现有部署密钥')}</summary>
                  <Input className="mt-2" type="password" autoComplete="off" value={key}
                    onChange={event => setKey(event.target.value)} aria-label={t('Deployment key', '部署密钥')} />
                </details>
                <Button disabled={!!busy} onClick={() => void operate('start-actions')}><Play size={15} />{t('Start dynamic ontology', '启动动态本体')}</Button>
              </div>
            )}
          </>}
        </CardContent>
      </Card>
      {busy && <p role="status" className="text-sm text-muted-foreground lg:col-span-2">{t('Updating service status…', '正在更新服务状态…')}</p>}
      {notice && <p role={notice.ok ? 'status' : 'alert'} className={`break-words text-sm lg:col-span-2 ${notice.ok ? 'text-muted-foreground' : 'text-destructive'}`}>
        {notice.message ?? notice.response?.message ?? (notice.ok ? t('Action service connected.', 'Action 服务已连接。') : t('The service could not complete this request.', '服务未能完成本次请求。'))}
      </p>}
    </section>
  )
}

function ServiceAddress({ label, address }: { label: string; address: string }): React.JSX.Element {
  return <label className="block space-y-1 text-xs">{label}<Input readOnly value={address} className="font-mono" /></label>
}
