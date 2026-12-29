import { useState } from 'react'
import type { AttrInfo } from '../protocol'
import { dn } from '../api'
import { MemoryFiles } from './MemoryFiles'
import { t } from '../../../shared/i18n'
import { toast } from '../store'
import { useTextDraft, type Accepted } from '../textDraft'

type Props = { id: string; a: AttrInfo; onChange: (v: unknown) => Accepted }

/** Shows the form of test data while the field is empty: the signal names, then one row per step. */
const TEST_EXAMPLE = 'A B  Y\n0 0  0\n0 1  0\n1 0  0\n1 1  1'

export function AttrEditor({ id, a, onChange }: Props): React.JSX.Element {
  switch (a.type) {
    case 'bool':
      return <input id={id} type="checkbox" className="switch" checked={!!a.value} onChange={(e) => onChange(e.target.checked)} disabled={!a.enabled} />
    case 'enum':
      return (
        <select id={id} value={String(a.value)} onChange={(e) => onChange(e.target.value)} disabled={!a.enabled}>
          {a.options?.map((o) =>
            typeof o === 'string' ? null : (
              <option key={o.value} value={o.value}>
                {o.label}
              </option>
            ),
          )}
        </select>
      )
    case 'rotation':
      return (
        <div className="segmented" role="radiogroup" id={id}>
          {[0, 1, 2, 3].map((r) => (
            <button key={r} type="button" role="radio" aria-checked={a.value === r} onClick={() => onChange(r)} disabled={!a.enabled}>
              {r * 90}°
            </button>
          ))}
        </div>
      )
    case 'int':
      return <NumberEditor id={id} a={a} onChange={onChange} />
    case 'string':
    case 'invalue':
    case 'long': // 64 bits do not fit into a JavaScript number; the core reads the text
      return <TextEditor id={id} a={a} onChange={onChange} />
    case 'text':
      return <AreaEditor id={id} a={a} onChange={onChange} rows={4} />
    case 'testcase':
      return <AreaEditor id={id} a={a} onChange={onChange} rows={12} code />
    case 'data':
      return (
        <MemoryFiles target={a.memory} key={`${a.memory?.docId}:${a.memory?.element}`}>
          <DataEditor id={id} a={a} onChange={onChange} />
        </MemoryFiles>
      )
    case 'color':
      return <ColorEditor id={id} a={a} onChange={onChange} />
    case 'file':
      return <FileEditor id={id} a={a} onChange={onChange} />
    case 'inverter':
      return <InverterEditor id={id} a={a} onChange={onChange} />
    case 'colorscheme':
      return <SchemeEditor id={id} a={a} onChange={onChange} />
    default:
      return <input id={id} value={String(a.value ?? '')} readOnly className="readonly" />
  }
}

function NumberEditor({ id, a, onChange }: Props): React.JSX.Element {
  const draft = useTextDraft(String(a.value), (text) => {
    const n = Number(text)
    return Number.isFinite(n) && onChange(Math.round(n))
  })
  const listId = a.suggestions ? `${id}-list` : undefined
  return (
    <>
      <input
        id={id}
        type="number"
        value={draft.text}
        readOnly={draft.readOnly}
        min={a.min}
        max={a.max}
        list={listId}
        disabled={!a.enabled}
        onChange={(e) => draft.type(e.target.value)}
        onBlur={() => void draft.send()}
        onKeyDown={(e) => {
          if (e.key === 'Enter') void draft.send()
          if (e.key === 'Escape') draft.reset()
        }}
      />
      {a.suggestions && (
        <datalist id={listId}>
          {a.suggestions.map((s) => (
            <option key={s} value={s} />
          ))}
        </datalist>
      )}
    </>
  )
}

function TextEditor({ id, a, onChange }: Props): React.JSX.Element {
  const draft = useTextDraft(String(a.value ?? ''), onChange)
  return (
    <input
      id={id}
      value={draft.text}
      readOnly={draft.readOnly}
      spellCheck={false}
      disabled={!a.enabled}
      onChange={(e) => draft.type(e.target.value)}
      onBlur={() => void draft.send()}
      onKeyDown={(e) => {
        if (e.key === 'Enter') void draft.send()
        if (e.key === 'Escape') draft.reset()
      }}
    />
  )
}

function AreaEditor({ id, a, onChange, rows, code }: Props & { rows: number; code?: boolean }): React.JSX.Element {
  const draft = useTextDraft(String(a.value ?? ''), onChange)
  return (
    <textarea
      id={id}
      className={code ? 'code' : undefined}
      placeholder={code ? TEST_EXAMPLE : undefined}
      rows={rows}
      value={draft.text}
      readOnly={draft.readOnly}
      spellCheck={false}
      disabled={!a.enabled}
      onChange={(e) => draft.type(e.target.value)}
      onBlur={() => void draft.send()}
      onKeyDown={(e) => {
        if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) void draft.send()
        if (e.key === 'Tab' && code) {
          e.preventDefault()
          const el = e.currentTarget
          const s = el.selectionStart
          draft.type(draft.text.slice(0, s) + '\t' + draft.text.slice(el.selectionEnd))
          requestAnimationFrame(() => el.setSelectionRange(s + 1, s + 1))
        }
      }}
    />
  )
}

function DataEditor({ id, a, onChange }: Props): React.JSX.Element {
  const words = (a.value as string[]) ?? []
  const [error, setError] = useState(false)
  const draft = useTextDraft(words.join(' '), (text) => {
    const parts = text.split(/[\s,]+/).filter(Boolean)
    if (parts.some((p) => !/^[0-9a-fA-F]+$/.test(p))) {
      setError(true)
      toast(t('refusedText'), 'error')
      return false
    }
    setError(false)
    return onChange(parts)
  })
  return (
    <textarea
      id={id}
      className="code"
      rows={6}
      value={draft.text}
      readOnly={draft.readOnly}
      aria-invalid={error}
      spellCheck={false}
      onChange={(e) => draft.type(e.target.value)}
      onBlur={() => void draft.send()}
    />
  )
}

/**
 * Color picker. A part background that keeps Digital's default shows "Standard",
 * because the canvas draws it in the theme color, not in the stored yellow.
 */
function ColorEditor({ id, a, onChange }: Props): React.JSX.Element {
  const v = String(a.value ?? '#000000ff')
  const themed = a.key === 'backgroundColor' && a.isDefault
  return (
    <div className="color-editor">
      <input
        id={id}
        type="color"
        className={themed ? 'themed' : undefined}
        value={v.slice(0, 7)}
        disabled={!a.enabled}
        onChange={(e) => onChange(e.target.value + 'ff')}
      />
      {themed ? (
        <span className="muted small">{t('colorStandard')}</span>
      ) : (
        a.default && !a.isDefault && (
          <button type="button" className="link small" onClick={() => onChange(a.default)}>
            {t('colorReset')}
          </button>
        )
      )}
    </div>
  )
}

function FileEditor({ id, a, onChange }: Props): React.JSX.Element {
  const draft = useTextDraft(String(a.value ?? ''), onChange)
  return (
    <div className="file-editor">
      <input id={id} value={draft.text} readOnly={draft.readOnly} spellCheck={false} onChange={(e) => draft.type(e.target.value)} onBlur={() => void draft.send()} />
      <button
        type="button"
        onClick={async () => {
          const r = (await dn.openDialog({ filters: [{ name: '*', extensions: ['*'] }] })) as string[]
          if (r[0]) onChange(r[0])
        }}
      >
        …
      </button>
    </div>
  )
}

function InverterEditor({ id, a, onChange }: Props): React.JSX.Element {
  // A second quick click must keep the first one, which the core has not answered yet.
  const draft = useTextDraft(JSON.stringify(a.value ?? []), (text) => onChange(JSON.parse(text)))
  const inverted = new Set(JSON.parse(draft.text) as string[])
  const options = (a.options ?? []) as string[]
  return (
    <div className="checks" id={id}>
      {options.map((name) => (
        <label key={name}>
          <input
            type="checkbox"
            checked={inverted.has(name)}
            onChange={(e) => {
              const next = new Set(inverted)
              if (e.target.checked) next.add(name)
              else next.delete(name)
              draft.type(JSON.stringify([...next]))
              void draft.send(true)
            }}
          />
          {name}
        </label>
      ))}
    </div>
  )
}

/** All colors of a custom color scheme, one picker per color key. */
function SchemeEditor({ id, a, onChange }: Props): React.JSX.Element {
  const colors = (a.value as Record<string, string>) ?? {}
  return (
    <div className="scheme-editor" id={id}>
      {Object.entries(colors).map(([k, v]) => (
        <label key={k} className="scheme-row">
          <input
            type="color"
            value={v.slice(0, 7)}
            disabled={!a.enabled}
            onChange={(e) => onChange({ ...colors, [k]: e.target.value + v.slice(7, 9) })}
          />
          <span className="mono small">{k.toLowerCase().replace(/_/g, ' ')}</span>
        </label>
      ))}
    </div>
  )
}
