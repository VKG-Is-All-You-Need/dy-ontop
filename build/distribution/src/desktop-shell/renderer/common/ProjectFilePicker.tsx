import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Check, ChevronsUpDown, FolderOpen, Upload, X } from 'lucide-react'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from '@/components/ui/collapsible'
import {
  Command,
  CommandEmpty,
  CommandGroup,
  CommandInput,
  CommandItem,
  CommandList
} from '@/components/ui/command'
import { Input } from '@/components/ui/input'
import { Popover, PopoverContent, PopoverTrigger } from '@/components/ui/popover'
import { Progress } from '@/components/ui/progress'
import type { Request } from '../OntologyWorkspace'

const CHUNK_BYTES = 256 * 1024

type FileListResponse = {
  ok?: boolean
  archives?: string[]
  overview?: {
    filesByRole?: Record<string, string[]>
  }
  message?: string
}

type UploadResultMeta = {
  relativePath: string
  sizeBytes: number
  sha256: string
  detectedCategory?: string
  detectedAdapter?: string
  suggestedLabel?: string
}

function arrayBufferToBase64(buffer: Uint8Array): string {
  let binary = ''
  const sliceSize = 0x8000
  for (let i = 0; i < buffer.length; i += sliceSize) {
    binary += String.fromCharCode(...buffer.subarray(i, i + sliceSize))
  }
  return btoa(binary)
}

function matchesExtensions(path: string, extensions?: string[]): boolean {
  if (!extensions || extensions.length === 0) return true
  const lower = path.toLowerCase()
  return extensions.some(ext => {
    const clean = ext.startsWith('.') ? ext.toLowerCase() : `.${ext.toLowerCase()}`
    return lower.endsWith(clean)
  })
}

export async function uploadProjectFileChunked(
  request: Request,
  projectId: string,
  file: File,
  options: {
    targetDir?: string
    fileName?: string
    overwrite?: boolean
    onProgress?: (pct: number, sent: number, total: number) => void
  } = {}
): Promise<
  | ({ ok: true } & UploadResultMeta)
  | { ok: false; code?: string; suggestedName?: string; message: string }
> {
  const targetName = options.fileName || file.name
  const begin = (await request('upload-project-file-begin', {
    projectId,
    targetDir: options.targetDir || '',
    fileName: targetName,
    totalBytes: file.size,
    overwrite: options.overwrite === true
  })) as {
    ok?: boolean
    uploadId?: string
    chunkBytes?: number
    code?: string
    suggestedName?: string
    message?: string
    error?: string
  }
  if (!begin.ok || !begin.uploadId) {
    return {
      ok: false,
      code: begin.code,
      suggestedName: begin.suggestedName,
      message: begin.message || begin.error || 'Upload initialization failed.'
    }
  }
  const uploadId = begin.uploadId
  const chunkSize = Math.min(CHUNK_BYTES, Math.max(1024, Number(begin.chunkBytes) || CHUNK_BYTES))
  try {
    let offset = 0
    let index = 0
    if (file.size === 0) {
      const emptyRes = (await request('upload-project-file-chunk', {
        projectId,
        uploadId,
        index: 0,
        dataBase64: ''
      })) as { ok?: boolean; message?: string }
      if (!emptyRes.ok) {
        await request('upload-project-file-abort', { projectId, uploadId }).catch(() => {})
        return { ok: false, message: emptyRes.message || 'Chunk upload failed.' }
      }
      options.onProgress?.(100, 0, 0)
    } else {
      while (offset < file.size) {
        const end = Math.min(file.size, offset + chunkSize)
        const slice = new Uint8Array(await file.slice(offset, end).arrayBuffer())
        const dataBase64 = arrayBufferToBase64(slice)
        const chunkRes = (await request('upload-project-file-chunk', {
          projectId,
          uploadId,
          index,
          dataBase64
        })) as { ok?: boolean; message?: string }
        if (!chunkRes.ok) {
          await request('upload-project-file-abort', { projectId, uploadId }).catch(() => {})
          return { ok: false, message: chunkRes.message || 'Chunk upload failed.' }
        }
        offset = end
        index += 1
        options.onProgress?.(Math.round((offset / file.size) * 100), offset, file.size)
      }
    }
    const commit = (await request('upload-project-file-commit', {
      projectId,
      uploadId
    })) as {
      ok?: boolean
      code?: string
      suggestedName?: string
      message?: string
      error?: string
    } & Partial<UploadResultMeta>
    if (!commit.ok || !commit.relativePath) {
      return {
        ok: false,
        code: commit.code,
        suggestedName: commit.suggestedName,
        message: commit.message || commit.error || 'Upload commit failed.'
      }
    }
    return {
      ok: true,
      relativePath: commit.relativePath,
      sizeBytes: commit.sizeBytes ?? file.size,
      sha256: commit.sha256 ?? '',
      detectedCategory: commit.detectedCategory,
      detectedAdapter: commit.detectedAdapter,
      suggestedLabel: commit.suggestedLabel
    }
  } catch (error) {
    await request('upload-project-file-abort', { projectId, uploadId }).catch(() => {})
    return {
      ok: false,
      message: error instanceof Error ? error.message : 'Upload interrupted.'
    }
  }
}

export function ProjectFilePicker({
  projectId,
  request,
  value,
  onChange,
  chinese,
  role,
  extensions,
  targetDir = '',
  placeholder,
  allowUpload = true,
  allowManualPath = true,
  compact = false,
  disabled = false,
  dataTestId,
  onUploaded,
  onNativePick
}: {
  projectId: string
  request: Request
  value: string
  onChange: (relativePath: string) => void
  chinese: boolean
  role?: string
  extensions?: string[]
  targetDir?: string
  placeholder?: string
  allowUpload?: boolean
  allowManualPath?: boolean
  compact?: boolean
  disabled?: boolean
  dataTestId?: string
  onUploaded?: (meta: UploadResultMeta) => void
  onNativePick?: () => void
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const [open, setOpen] = useState(false)
  const [loading, setLoading] = useState(false)
  const [filesByGroup, setFilesByGroup] = useState<Array<{ group: string; paths: string[] }>>([])
  const [uploading, setUploading] = useState(false)
  const [progress, setProgress] = useState(0)
  const [dragActive, setDragActive] = useState(false)
  const [manualOpen, setManualOpen] = useState(false)
  const [error, setError] = useState('')
  const [conflict, setConflict] = useState<{ file: File; suggestedName: string; message: string } | null>(null)
  const inputRef = useRef<HTMLInputElement | null>(null)
  const nativeDialogs =
    typeof window !== 'undefined' && Boolean((window as { dyontop?: { nativeDialogs?: boolean } }).dyontop?.nativeDialogs)

  const refreshFiles = useCallback(async () => {
    setLoading(true)
    try {
      const res = (await request('list-project-files', { projectId, role })) as FileListResponse
      if (!res.ok) return
      const byRole = res.overview?.filesByRole ?? {}
      const groups: Array<{ group: string; paths: string[] }> = []
      const seen = new Set<string>()
      const addGroup = (group: string, raw: string[] | undefined): void => {
        if (!raw || raw.length === 0) return
        const filtered = raw.filter(p => matchesExtensions(p, extensions) && !seen.has(p))
        if (filtered.length === 0) return
        filtered.forEach(p => seen.add(p))
        groups.push({ group, paths: filtered })
      }
      if (role && byRole[role]) {
        addGroup(role, byRole[role])
      }
      for (const [k, list] of Object.entries(byRole)) {
        if (k !== role) addGroup(k, list)
      }
      if (res.archives && (!extensions || matchesExtensions('x.zip', extensions))) {
        addGroup('archives', res.archives)
      }
      setFilesByGroup(groups)
    } finally {
      setLoading(false)
    }
  }, [extensions, projectId, request, role])

  useEffect(() => {
    if (open) {
      refreshFiles().catch(() => {})
    }
  }, [open, refreshFiles])

  const allFlat = useMemo(() => filesByGroup.flatMap(g => g.paths), [filesByGroup])

  const runUpload = useCallback(
    async (file: File, opts: { fileName?: string; overwrite?: boolean } = {}) => {
      setError('')
      setConflict(null)
      setUploading(true)
      setProgress(0)
      try {
        const res = await uploadProjectFileChunked(request, projectId, file, {
          targetDir,
          fileName: opts.fileName,
          overwrite: opts.overwrite,
          onProgress: pct => setProgress(pct)
        })
        if (!res.ok) {
          if (res.code === 'FILE_EXISTS' && res.suggestedName) {
            setConflict({ file, suggestedName: res.suggestedName, message: res.message })
          } else {
            setError(res.message)
          }
          return
        }
        onChange(res.relativePath)
        onUploaded?.({
          relativePath: res.relativePath,
          sizeBytes: res.sizeBytes,
          sha256: res.sha256,
          detectedCategory: res.detectedCategory,
          detectedAdapter: res.detectedAdapter,
          suggestedLabel: res.suggestedLabel
        })
        await refreshFiles()
      } finally {
        setUploading(false)
      }
    },
    [onChange, onUploaded, projectId, refreshFiles, request, targetDir]
  )

  const handleFileList = (list: FileList | null): void => {
    if (!list || list.length === 0) return
    const file = list[0]
    runUpload(file).catch(() => {})
    if (inputRef.current) inputRef.current.value = ''
  }

  return (
    <div
      className="space-y-1.5"
      data-project-file-picker={dataTestId || role || 'default'}
      onDragOver={e => {
        if (!allowUpload || disabled) return
        e.preventDefault()
        setDragActive(true)
      }}
      onDragLeave={() => setDragActive(false)}
      onDrop={e => {
        if (!allowUpload || disabled) return
        e.preventDefault()
        setDragActive(false)
        handleFileList(e.dataTransfer.files)
      }}
    >
      <div className="flex flex-wrap items-center gap-1.5">
        <Popover open={open} onOpenChange={setOpen}>
          <PopoverTrigger asChild>
            <Button
              type="button"
              variant="outline"
              size={compact ? 'sm' : 'default'}
              disabled={disabled}
              className={`min-w-0 flex-1 justify-between font-mono text-xs font-normal ${dragActive ? 'border-primary ring-2 ring-primary/20' : ''}`}
              data-file-picker-trigger={dataTestId || role || 'default'}
            >
              <span className="truncate text-left">
                {value || placeholder || t('Select or upload project file…', '选择或上传项目文件…')}
              </span>
              <ChevronsUpDown className="ml-2 size-3.5 shrink-0 opacity-50" />
            </Button>
          </PopoverTrigger>
          <PopoverContent className="w-80 p-0" align="start">
            <Command>
              <CommandInput placeholder={t('Search project files…', '搜索项目文件…')} />
              <CommandList>
                <CommandEmpty>
                  {loading ? t('Scanning project…', '扫描项目中…') : t('No matching files in project.', '项目中无匹配文件。')}
                </CommandEmpty>
                {filesByGroup.map(g => (
                  <CommandGroup key={g.group} heading={g.group}>
                    {g.paths.map(path => (
                      <CommandItem
                        key={path}
                        value={path}
                        onSelect={() => {
                          onChange(path)
                          setOpen(false)
                        }}
                      >
                        <Check className={`mr-2 size-3.5 ${value === path ? 'opacity-100' : 'opacity-0'}`} />
                        <span className="truncate font-mono text-xs">{path}</span>
                      </CommandItem>
                    ))}
                  </CommandGroup>
                ))}
              </CommandList>
            </Command>
          </PopoverContent>
        </Popover>

        {allowUpload ? (
          <>
            <input
              ref={inputRef}
              type="file"
              accept={extensions && extensions.length > 0 ? extensions.join(',') : undefined}
              className="sr-only"
              data-file-upload-input={dataTestId || role || 'default'}
              onChange={e => handleFileList(e.target.files)}
            />
            <Button
              type="button"
              variant="outline"
              size={compact ? 'sm' : 'default'}
              disabled={disabled || uploading}
              onClick={() => inputRef.current?.click()}
              data-file-upload-button={dataTestId || role || 'default'}
            >
              <Upload className="mr-1.5 size-3.5" />
              {t('Upload', '上传')}
            </Button>
          </>
        ) : null}

        {nativeDialogs && onNativePick ? (
          <Button
            type="button"
            variant="ghost"
            size="sm"
            disabled={disabled}
            onClick={onNativePick}
            title={t('Open native file dialog', '打开系统文件对话框')}
          >
            <FolderOpen className="size-3.5" />
          </Button>
        ) : null}

        {value && !disabled ? (
          <Button
            type="button"
            variant="ghost"
            size="sm"
            className="px-2"
            onClick={() => onChange('')}
            title={t('Clear selection', '清除选择')}
          >
            <X className="size-3.5" />
          </Button>
        ) : null}
      </div>

      {uploading ? (
        <div className="space-y-1 rounded border bg-muted/40 px-2 py-1.5" data-file-upload-progress>
          <div className="flex items-center justify-between text-[11px] text-muted-foreground">
            <span>{t('Uploading in 256 KiB encrypted chunks…', '正在按 256 KiB 分块加密上传…')}</span>
            <span className="font-mono">{progress}%</span>
          </div>
          <Progress value={progress} className="h-1.5" />
        </div>
      ) : null}

      {conflict ? (
        <div
          className="flex flex-wrap items-center justify-between gap-2 rounded border border-amber-500/40 bg-amber-500/10 px-2.5 py-2 text-xs"
          data-file-upload-conflict
        >
          <span className="text-foreground">
            {conflict.message}{' '}
            <Badge variant="outline" className="ml-1 font-mono text-[10px]">
              {conflict.suggestedName}
            </Badge>
          </span>
          <div className="flex items-center gap-1.5">
            <Button
              type="button"
              size="sm"
              variant="outline"
              data-file-conflict-overwrite
              onClick={() => runUpload(conflict.file, { overwrite: true })}
            >
              {t('Overwrite', '覆盖')}
            </Button>
            <Button
              type="button"
              size="sm"
              data-file-conflict-rename
              onClick={() => runUpload(conflict.file, { fileName: conflict.suggestedName })}
            >
              {t(`Use ${conflict.suggestedName}`, `使用 ${conflict.suggestedName}`)}
            </Button>
            <Button type="button" size="sm" variant="ghost" onClick={() => setConflict(null)}>
              {t('Cancel', '取消')}
            </Button>
          </div>
        </div>
      ) : null}

      {error ? (
        <div className="rounded border border-destructive/40 bg-destructive/10 px-2.5 py-1.5 text-xs text-destructive" data-file-upload-error>
          {error}
        </div>
      ) : null}

      {allowManualPath ? (
        <Collapsible open={manualOpen} onOpenChange={setManualOpen}>
          <CollapsibleTrigger asChild>
            <button
              type="button"
              className="text-[11px] text-muted-foreground underline-offset-2 hover:text-foreground hover:underline"
            >
              {manualOpen
                ? t('Hide relative path input', '收起相对路径输入')
                : t('Specify new relative path manually', '手动指定新相对路径')}
              {allFlat.length > 0 ? ` (${allFlat.length})` : ''}
            </button>
          </CollapsibleTrigger>
          <CollapsibleContent className="pt-1">
            <Input
              value={value}
              onChange={e => onChange(e.target.value)}
              placeholder={placeholder || 'data/items.csv'}
              className="h-8 font-mono text-xs"
              disabled={disabled}
            />
          </CollapsibleContent>
        </Collapsible>
      ) : null}
    </div>
  )
}
