import { useEffect, useRef, useState } from 'react'
import { create } from 'zustand'
import { edit, openPath, run } from '../actions'
import { core } from '../api'
import { activeDoc, toast, useStore } from '../store'
import { t } from '../../../shared/i18n'
import type { Snapshot } from '../protocol'
import { onlySaved } from '../sameCircuit'
import './rename.css'

/** What a new name would change. The core makes it for each name that the user types. */
type Plan = {
  old: string
  tunnels: number
  parts: number
  tests: number
  /** Test cases with an error in the text. They stay as they are. */
  brokenTests: string[]
  order: boolean
  symbol: boolean
  sameNameElsewhere: boolean
  joins: boolean
  error?: 'empty' | 'used' | 'test'
  errorAt?: string
}
type UsedIn = { path: string; inverted: boolean }
type Target = { docId: number; snapshot: Snapshot; element: number; plan: Plan }

const useRename = create<{ target: Target | null }>(() => ({ target: null }))

const getPlan = (docId: number, element: number, name: string): Promise<Plan> => core<Plan>('rename.plan', { docId, element, name })

/** Asks for the new name of the selected signal, or says what to select. */
export async function openRename(): Promise<void> {
  const d = activeDoc()
  if (!d) return
  if (d.sim) return toast(t('editLocked'))
  const { elements } = d.selection
  if (elements.length !== 1 || d.snapshot.locked) return toast(t('renameSelect'))
  const plan = await getPlan(d.id, elements[0], '')
  if (!plan.old) return toast(t('renameNoName'))
  const now = activeDoc()
  if (now?.id !== d.id || !onlySaved(d.snapshot, now.snapshot) || now.sim) return
  useRename.setState({ target: { docId: d.id, snapshot: d.snapshot, element: elements[0], plan: { ...plan, error: undefined } } })
}

export function RenameSheet(): React.JSX.Element | null {
  const target = useRename((s) => s.target)
  const valid = useStore((s) => {
    const d = s.docs.find((x) => x.id === target?.docId)
    return !!d && !!target && s.activeId === d.id && onlySaved(target.snapshot, d.snapshot) && !d.sim
  })
  useEffect(() => {
    if (target && !valid) useRename.setState({ target: null })
  }, [target, valid])
  return target && valid ? <Sheet target={target} /> : null
}

function Sheet({ target }: { target: Target }): React.JSX.Element {
  const { docId, element } = target
  const old = target.plan.old
  const [name, setName] = useState(old)
  const [plan, setPlan] = useState(target.plan)
  const [usedIn, setUsedIn] = useState<UsedIn[]>([])
  const input = useRef<HTMLInputElement>(null)
  const button = useRef<HTMLButtonElement>(null)
  const latest = useRef(old)

  const close = (): void => {
    useRename.setState({ target: null })
    window.dispatchEvent(new CustomEvent('dn-view', { detail: 'focusCanvas' }))
  }

  useEffect(() => {
    input.current?.select()
    core<{ files: UsedIn[] }>('rename.files', { docId, element })
      .then((r) => setUsedIn(r.files))
      .catch(() => setUsedIn([]))
  }, [docId, element])

  const change = (value: string): void => {
    setName(value)
    latest.current = value
    run(getPlan(docId, element, value).then((p) => latest.current === value && setPlan(p)))
  }

  /** Two nets become one only with the button that says so, never with Enter in the text field. */
  const submit = async (join: boolean): Promise<void> => {
    if (name.trim() === old) return close()
    const p = await getPlan(docId, element, name)
    if (p.error || (p.joins && !join)) {
      setPlan(p)
      if (p.joins) requestAnimationFrame(() => button.current?.focus())
      return
    }
    close()
    await edit('rename.apply', { element, name, join: p.joins, label: t('renameUndo', old, name.trim()) }, { elements: [element], wires: [] })
  }

  const unchanged = name.trim() === old
  const error = unchanged ? undefined : plan.error
  const joins = !unchanged && !error && plan.joins
  const inverted = usedIn.filter((f) => f.inverted)

  return (
    <div className="sheet-backdrop" onPointerDown={close}>
      <div
        className="sheet prompt-sheet rename-sheet"
        role="dialog"
        tabIndex={-1}
        aria-label={t('renameTitle', old)}
        onPointerDown={(e) => e.stopPropagation()}
        onKeyDown={(e) => {
          if (e.key === 'Escape') close()
          if (!e.metaKey && !e.ctrlKey) e.stopPropagation()
        }}
      >
        <header>
          <h2>{t('renameTitle', old)}</h2>
        </header>
        <div className="order-body">
          <label htmlFor="dn-rename">{t('renameLabel')}</label>
          <input
            id="dn-rename"
            ref={input}
            autoFocus
            value={name}
            spellCheck={false}
            aria-invalid={!!error}
            aria-describedby="dn-rename-info"
            onChange={(e) => change(e.target.value)}
            onKeyDown={(e) => e.key === 'Enter' && !e.repeat && run(submit(false))}
          />
          <div id="dn-rename-info" className="rename-info" aria-live="polite">
            {error && <p className="error">{errorText(error, name.trim(), plan.errorAt)}</p>}
            {joins && <p className="error">{t('renameJoins', name.trim())}</p>}
            {!error && <p>{t('renameChanges', summary(plan))}</p>}
            {plan.sameNameElsewhere && <p>{t('renameSameName', old)}</p>}
            {plan.brokenTests.length > 0 && <p>{t('renameBrokenTests', plan.brokenTests.map((x) => x || t('renameUnnamedTest')).join(', '))}</p>}
          </div>
          {usedIn.length > 0 && (
            <div className="rename-files">
              <p>{t('renameUsedIn')}</p>
              <ul>
                {usedIn.map((f) => (
                  <li key={f.path}>
                    <button
                      type="button"
                      className="link"
                      title={f.path}
                      onClick={() => {
                        close()
                        run(openPath(f.path))
                      }}
                    >
                      {f.path.replace(/^.*[\\/]/, '')}
                    </button>
                    {f.inverted && <span className="error"> {t('renameInverted')}</span>}
                  </li>
                ))}
              </ul>
              {inverted.length > 0 && <p className="error">{t('renameInvertedHint', old)}</p>}
            </div>
          )}
          <div className="sheet-actions">
            <button type="button" onClick={close}>{t('cancel')}</button>
            <button
              type="button"
              ref={button}
              className="primary"
              disabled={!!error || unchanged}
              onKeyDown={(e) => e.repeat && e.preventDefault()}
              onClick={() => run(submit(joins))}
            >
              {joins ? t('renameJoin') : t('renameApply')}
            </button>
          </div>
        </div>
      </div>
    </div>
  )
}

function errorText(error: NonNullable<Plan['error']>, name: string, at = ''): string {
  if (error === 'empty') return t('renameEmpty')
  if (error === 'used') return t('renameUsed', name)
  return t('renameTest', name, at || t('renameUnnamedTest'))
}

function summary(p: Plan): string {
  const count = (n: number, one: Parameters<typeof t>[0], many: Parameters<typeof t>[0]): string[] => (n === 0 ? [] : [n === 1 ? t(one) : t(many, n)])
  return [
    ...count(p.parts, 'renamePart', 'renameParts'),
    ...count(p.tunnels, 'renameTunnel', 'renameTunnels'),
    ...count(p.tests, 'renameTestcase', 'renameTestcases'),
    ...(p.order ? [t('renameOrder')] : []),
    ...(p.symbol ? [t('renameSymbol')] : []),
  ].join(', ')
}
