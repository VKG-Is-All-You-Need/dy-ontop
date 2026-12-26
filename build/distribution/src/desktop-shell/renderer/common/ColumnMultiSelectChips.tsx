import { useState } from 'react'
import { Check, Plus, X } from 'lucide-react'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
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

export type ColumnOption = {
  name: string
  type?: string
}

export function ColumnMultiSelectChips({
  availableColumns,
  selected,
  onChange,
  chinese,
  placeholder,
  allowCustom = true,
  disabled = false,
  dataTestId
}: {
  availableColumns: ColumnOption[]
  selected: string[]
  onChange: (next: string[]) => void
  chinese: boolean
  placeholder?: string
  allowCustom?: boolean
  disabled?: boolean
  dataTestId?: string
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const [open, setOpen] = useState(false)
  const [customName, setCustomName] = useState('')

  const toggle = (name: string): void => {
    if (selected.includes(name)) {
      onChange(selected.filter(item => item !== name))
    } else {
      onChange([...selected, name])
    }
  }

  const addCustom = (): void => {
    const trimmed = customName.trim()
    if (!trimmed) return
    if (!selected.includes(trimmed)) onChange([...selected, trimmed])
    setCustomName('')
  }

  return (
    <div className="space-y-1.5" data-column-chips={dataTestId || 'default'}>
      <div className="flex flex-wrap items-center gap-1">
        {selected.length === 0 ? (
          <span className="text-[11px] text-muted-foreground">
            {placeholder || t('No columns selected', '未选择列')}
          </span>
        ) : null}
        {selected.map(col => (
          <Badge key={col} variant="secondary" className="gap-1 pr-1 font-mono text-[10px]">
            {col}
            {!disabled ? (
              <button
                type="button"
                className="rounded-sm opacity-70 hover:opacity-100"
                onClick={() => onChange(selected.filter(item => item !== col))}
                aria-label={`Remove ${col}`}
              >
                <X className="size-2.5" />
              </button>
            ) : null}
          </Badge>
        ))}

        {!disabled ? (
          <Popover open={open} onOpenChange={setOpen}>
            <PopoverTrigger asChild>
              <Button type="button" size="sm" variant="outline" className="h-6 px-2 text-[11px]">
                <Plus className="mr-1 size-3" />
                {t('Pick Columns', '选择列')}
              </Button>
            </PopoverTrigger>
            <PopoverContent className="w-72 p-0" align="start">
              <Command>
                <CommandInput placeholder={t('Filter columns…', '筛选列名…')} />
                <CommandList>
                  <CommandEmpty>{t('No probed columns available.', '暂无已探测列。')}</CommandEmpty>
                  <CommandGroup>
                    {availableColumns.map(col => {
                      const active = selected.includes(col.name)
                      return (
                        <CommandItem key={col.name} value={col.name} onSelect={() => toggle(col.name)}>
                          <Check className={`mr-2 size-3.5 ${active ? 'opacity-100' : 'opacity-0'}`} />
                          <span className="flex-1 truncate font-mono text-xs">{col.name}</span>
                          {col.type ? (
                            <span className="ml-2 text-[10px] text-muted-foreground">{col.type}</span>
                          ) : null}
                        </CommandItem>
                      )
                    })}
                  </CommandGroup>
                </CommandList>
              </Command>
              {availableColumns.length > 0 ? (
                <div className="flex items-center justify-between border-t px-2 py-1.5">
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    className="h-6 px-2 text-[11px]"
                    onClick={() => onChange(availableColumns.map(c => c.name))}
                  >
                    {t('Select all', '全选')}
                  </Button>
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    className="h-6 px-2 text-[11px]"
                    onClick={() => onChange([])}
                  >
                    {t('Clear', '清空')}
                  </Button>
                </div>
              ) : null}
              {allowCustom ? (
                <div className="flex items-center gap-1 border-t p-2">
                  <Input
                    value={customName}
                    onChange={e => setCustomName(e.target.value)}
                    onKeyDown={e => {
                      if (e.key === 'Enter') {
                        e.preventDefault()
                        addCustom()
                      }
                    }}
                    placeholder={t('Custom column name…', '输入自定义列名…')}
                    className="h-7 font-mono text-xs"
                  />
                  <Button type="button" size="sm" className="h-7 px-2" onClick={addCustom}>
                    {t('Add', '添加')}
                  </Button>
                </div>
              ) : null}
            </PopoverContent>
          </Popover>
        ) : null}
      </div>
    </div>
  )
}
