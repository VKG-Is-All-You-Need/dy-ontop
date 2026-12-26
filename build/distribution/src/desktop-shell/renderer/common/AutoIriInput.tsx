import { useMemo, useState } from 'react'
import { ChevronDown, ChevronRight } from 'lucide-react'
import { Badge } from '@/components/ui/badge'
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from '@/components/ui/collapsible'
import { Input } from '@/components/ui/input'

export function deriveIriLocalSlug(label: string, casing: 'PascalCase' | 'camelCase'): string {
  const words = label
    .normalize('NFKD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/[^A-Za-z0-9]+/g, ' ')
    .trim()
    .split(/\s+/)
    .filter(Boolean)
  if (words.length === 0) {
    return casing === 'PascalCase' ? 'Entity' : 'property'
  }
  const transformed = words.map((w, idx) => {
    const low = w.toLowerCase()
    if (casing === 'camelCase' && idx === 0) return low
    return low.charAt(0).toUpperCase() + low.slice(1)
  })
  const joined = transformed.join('')
  return /^[0-9]/.test(joined) ? `${casing === 'PascalCase' ? 'Item' : 'prop'}${joined}` : joined
}

export function ensureUniqueIri(baseIri: string, existingIris?: Iterable<string>): string {
  if (!existingIris) return baseIri
  const taken = new Set(existingIris)
  if (!taken.has(baseIri)) return baseIri
  let i = 2
  while (taken.has(`${baseIri}${i}`)) i += 1
  return `${baseIri}${i}`
}

export function resolveNamespaceAndPrefix(
  prefixes?: Record<string, string>,
  fallbackNs = 'https://example.org/model#'
): { namespace: string; prefix: string } {
  if (prefixes) {
    const entries = Object.entries(prefixes).filter(
      ([p, ns]) =>
        p &&
        ns &&
        !['owl', 'rdf', 'rdfs', 'xsd', 'sh', 'prov', 'dcterms', 'dy'].includes(p.toLowerCase())
    )
    if (entries.length > 0) {
      return { prefix: entries[0][0], namespace: entries[0][1] }
    }
  }
  return { prefix: 'ex', namespace: fallbackNs }
}

export function AutoIriInput({
  labelValue,
  onLabelChange,
  iriValue,
  onIriChange,
  namespace,
  prefix = 'ex',
  casing = 'PascalCase',
  existingIris,
  labelTitle,
  labelPlaceholder,
  chinese,
  dataTestId
}: {
  labelValue: string
  onLabelChange?: (next: string) => void
  iriValue: string
  onIriChange: (nextIri: string) => void
  namespace: string
  prefix?: string
  casing?: 'PascalCase' | 'camelCase'
  existingIris?: string[]
  labelTitle?: string
  labelPlaceholder?: string
  chinese: boolean
  dataTestId?: string
}): React.JSX.Element {
  const t = (en: string, zh: string): string => (chinese ? zh : en)
  const [manualOverride, setManualOverride] = useState(false)
  const [customOpen, setCustomOpen] = useState(false)

  const compactPreview = useMemo(() => {
    if (!iriValue) return ''
    if (iriValue.startsWith(namespace)) {
      return `${prefix}:${iriValue.slice(namespace.length)}`
    }
    const idx = Math.max(iriValue.lastIndexOf('#'), iriValue.lastIndexOf('/'))
    return idx >= 0 && idx + 1 < iriValue.length ? iriValue.slice(idx + 1) : iriValue
  }, [iriValue, namespace, prefix])

  const handleLabelChange = (next: string): void => {
    onLabelChange?.(next)
    if (!manualOverride) {
      const slug = deriveIriLocalSlug(next, casing)
      const nsClean = namespace.endsWith('#') || namespace.endsWith('/') ? namespace : `${namespace}#`
      onIriChange(ensureUniqueIri(`${nsClean}${slug}`, existingIris))
    }
  }

  return (
    <div className="space-y-1.5" data-auto-iri-input={dataTestId || 'default'}>
      {onLabelChange ? (
        <div className="space-y-1">
          {labelTitle ? <label className="text-xs font-medium text-foreground">{labelTitle}</label> : null}
          <Input
            value={labelValue}
            onChange={e => handleLabelChange(e.target.value)}
            placeholder={
              labelPlaceholder ||
              (casing === 'PascalCase'
                ? t('Display label (e.g. Cooling Pump)', '显示名称（例如 冷却泵 / Cooling Pump）')
                : t('Display label (e.g. Located In)', '显示名称（例如 所属车间 / locatedIn）'))
            }
            className="h-8 text-xs"
            data-auto-iri-label={dataTestId || 'default'}
          />
        </div>
      ) : null}

      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex min-w-0 items-center gap-1.5 text-[11px] text-muted-foreground">
          <span>{t('IRI:', '标识:')}</span>
          <Badge variant="secondary" className="max-w-[240px] truncate font-mono text-[10px]">
            {compactPreview || '—'}
          </Badge>
        </div>
        <Collapsible open={customOpen} onOpenChange={setCustomOpen}>
          <CollapsibleTrigger asChild>
            <button
              type="button"
              className="flex items-center gap-0.5 text-[11px] text-muted-foreground hover:text-foreground"
            >
              {customOpen ? <ChevronDown className="size-3" /> : <ChevronRight className="size-3" />}
              {t('Custom IRI', '自定义 IRI')}
            </button>
          </CollapsibleTrigger>
          <CollapsibleContent className="pt-1.5">
            <Input
              value={iriValue}
              onChange={e => {
                setManualOverride(true)
                onIriChange(e.target.value)
              }}
              placeholder={`${namespace}${casing === 'PascalCase' ? 'Entity' : 'property'}`}
              className="h-7 w-72 max-w-full font-mono text-[11px]"
              data-auto-iri-custom={dataTestId || 'default'}
            />
          </CollapsibleContent>
        </Collapsible>
      </div>
    </div>
  )
}
