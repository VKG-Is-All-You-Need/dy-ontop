import { useEffect, useState } from 'react'
import { FileCode2, Save } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Textarea } from '@/components/ui/textarea'
import type { Request, Result } from './OntologyWorkspace'

const roles = [
  ['ontology', 'Ontology', '本体'],
  ['mapping', 'Read mapping', '读取映射'],
  ['lenses', 'Ontop Lenses', '虚拟视图 (Lenses)'],
  ['shapes', 'SHACL shapes', 'SHACL 约束形状'],
  ['functions', 'Ontology functions', '本体函数 (Functions)'],
  ['jdbc', 'JDBC connection', 'JDBC 连接'],
  ['facts', 'RDF facts', 'RDF 事实'],
  ['definitions', 'Action definitions', '动作定义'],
  ['writes', 'Write mapping', '写入映射'],
  ['workflows', 'Workflows and automations', '工作流与自动化'],
  ['server', 'Action deployment', 'Action 部署'],
  ['identities', 'Action caller roles', 'Action 调用者角色'],
  ['query', 'Default SPARQL query', '默认 SPARQL 查询'],
  ['business', 'Business object settings', '业务对象设置']
] as const

type Role = typeof roles[number][0]
export type ProjectConfig = {
  schemaVersion: 1
  workspace?: string
  actionEndpoint?: string
  files: Partial<Record<Role, string>>
}

export function ProjectConfiguration({ request, chinese, project, onChanged }: {
  request: Request
  chinese: boolean
  project: Result
  onChanged: (result?: Result) => void
}): React.JSX.Element {
  const t = (en: string, zh: string): string => chinese ? zh : en
  const saved = project.config!
  const [draft, setDraft] = useState(saved)
  const [role, setRole] = useState<Role>()
  const [file, setFile] = useState<Result>()
  const [content, setContent] = useState('')
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState<Result>()
  const fileLabel = roles.find(([key]) => key === role)
  const dirty = JSON.stringify(draft) !== JSON.stringify(saved)
  const fileDirty = !!file?.ok && content !== file.content

  useEffect(() => {
    if (!role) return
    let current = true
    setFile(undefined)
    void request('read-config-file', { role }).then(result => {
      if (!current) return
      setFile(result)
      setContent(result.content ?? '')
    })
    return () => { current = false }
  }, [project.revision, request, role])

  async function savePaths(): Promise<void> {
    setBusy(true)
    setNotice(undefined)
    const config: ProjectConfig = {
      schemaVersion: 1,
      workspace: draft.workspace?.trim() || undefined,
      actionEndpoint: draft.actionEndpoint?.trim() || undefined,
      files: Object.fromEntries(Object.entries(draft.files).filter(([, path]) => path?.trim())
        .map(([key, path]) => [key, path!.trim()]))
    }
    const result = await request('save-config', { config, revision: project.revision })
    setBusy(false)
    setNotice(result)
    if (result.ok && result.config) {
      setDraft(result.config)
      onChanged(result)
    }
  }

  async function saveFile(): Promise<void> {
    setBusy(true)
    setNotice(undefined)
    const result = await request('save-config-file', {
      role, content, revision: file?.revision, configRevision: project.revision
    })
    setBusy(false)
    setNotice(result)
    if (result.ok) {
      setFile(result)
      onChanged()
    }
  }

  return (
    <div className="mx-auto grid max-w-6xl gap-5 p-4 lg:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
      <form className="min-w-0 space-y-3" onSubmit={event => { event.preventDefault(); void savePaths() }}>
        <h3 className="text-sm font-semibold">dyontop.json</h3>
        <p className="text-xs text-muted-foreground">
          {t('Paths are relative to this project. Use an existing Studio ZIP, individual configuration files, or both.',
            '路径相对于此项目根目录。可关联现有 Studio ZIP、单独的配置文件，也可用配置文件覆盖 ZIP 中的对应项。')}
        </p>
        <label className="block space-y-1 text-xs">{t('Workspace ZIP', '工作区 ZIP')}
          <Input value={draft.workspace ?? ''} onChange={event => setDraft({ ...draft, workspace: event.target.value })} />
        </label>
        <label className="block space-y-1 text-xs">{t('Action service URL', 'Action 服务地址')}
          <Input type="url" value={draft.actionEndpoint ?? ''} onChange={event => setDraft({ ...draft, actionEndpoint: event.target.value })} />
        </label>
        <div className="space-y-2 border-t border-border pt-2">
          {roles.map(([key, en, zh]) => (
            <div className="flex items-end gap-2" key={key}>
              <label className="min-w-0 flex-1 space-y-1 text-xs">
                {t(en, zh)}
                <Input value={draft.files[key] ?? ''} onChange={event => setDraft({
                  ...draft, files: { ...draft.files, [key]: event.target.value }
                })} />
              </label>
              <Button type="button" variant={key === role ? 'secondary' : 'ghost'} size="icon"
                aria-label={t(`Edit ${en}`, `编辑${zh}`)} title={t(`Edit ${en}`, `编辑${zh}`)}
                disabled={busy || (fileDirty && key !== role)} onClick={() => { setNotice(undefined); setRole(key) }}>
                <FileCode2 size={16} />
              </Button>
            </div>
          ))}
        </div>
        <Button type="submit" disabled={busy || fileDirty || (!dirty && !!project.revision)}>
          <Save size={16} />{t('Save project configuration', '保存项目配置')}
        </Button>
      </form>
      <section className="min-w-0 space-y-3">
        {role && fileLabel ? <>
          <h3 className="text-sm font-semibold">{t(fileLabel[1], fileLabel[2])}</h3>
          <p className="break-all text-xs text-muted-foreground">
            {saved.files[role] ?? t('Save a relative file path to edit this configuration.', '保存项目内的相对路径后，即可编辑此配置。')}
          </p>
          {file?.inherited && <p className="text-xs text-muted-foreground">
            {t('Loaded from the project ZIP. Saving creates a project file that overrides this entry.',
              '内容来自项目 ZIP。保存后会创建项目文件，覆盖 ZIP 中的对应项。')}
          </p>}
          {file?.ok && <>
            <Textarea className="min-h-72 font-mono text-xs" spellCheck={false} aria-label={t(`${fileLabel[1]} content`, `${fileLabel[2]}内容`)}
              readOnly={!saved.files[role] || busy || dirty} value={content} onChange={event => setContent(event.target.value)} />
            <div className="flex gap-2">
              <Button disabled={busy || dirty || !saved.files[role] || !fileDirty} onClick={() => void saveFile()}>
                <Save size={16} />{t('Save file', '保存文件')}
              </Button>
              {fileDirty && <Button variant="ghost" disabled={busy} onClick={() => setContent(file.content ?? '')}>
                {t('Discard edits', '放弃修改')}
              </Button>}
            </div>
          </>}
          {file && !file.ok && <p role="alert" className="text-sm text-destructive">{file.message}</p>}
        </> : <p className="text-sm text-muted-foreground">{t('Select a configuration file to view or edit its contents.', '选择配置文件以查看或编辑内容。')}</p>}
        {notice && <p role={notice.ok ? 'status' : 'alert'} className={notice.ok ? 'text-sm text-muted-foreground' : 'text-sm text-destructive'}>
          {notice.ok ? t('Saved in this project.', '已保存到当前项目。') : notice.message}
        </p>}
      </section>
    </div>
  )
}
