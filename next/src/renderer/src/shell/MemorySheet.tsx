import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { core } from '../api'
import { useStore, type DocState } from '../store'
import type { Memory } from '../protocol'
import { t } from '../../../shared/i18n'
import { CloseIcon } from './Icon'
import './memory.css'

const REFRESH_MS = 300

/** Read one page at a time. A late reply must never replace a newer page. */
function useMemory(docId: number, element: number, offset: number) {
  const [page, setPage] = useState<Memory | null>()
  useEffect(() => {
    let live = true
    let timer: ReturnType<typeof setTimeout>
    async function load(): Promise<void> {
      const result = await core<Memory | null>('sim.memory', { docId, element, offset }).catch(() => null)
      if (!live) return
      setPage(result)
      if (result) timer = setTimeout(load, REFRESH_MS)
    }
    void load()
    return () => {
      live = false
      clearTimeout(timer)
    }
  }, [docId, element, offset])
  return page
}

export function MemorySheet({ doc, element }: { doc: DocState; element: number }): React.JSX.Element {
  return <MemoryView key={`${doc.id}:${element}`} docId={doc.id} element={element} />
}

function MemoryView({ docId, element }: { docId: number; element: number }): React.JSX.Element {
  const close = (): void => useStore.setState({ memoryOf: null })
  const [offset, setOffset] = useState(0)
  const [address, setAddress] = useState<number | null>(null)
  const [draft, setDraft] = useState('')
  const [invalid, setInvalid] = useState(false)
  const mem = useMemory(docId, element, offset)
  const closeButton = useRef<HTMLButtonElement>(null)
  useEffect(() => {
    if (mem === null) closeButton.current?.focus()
  }, [mem === null])
  const input = useRef<HTMLInputElement>(null)
  const sheet = useRef<HTMLDivElement>(null)
  const selected = useRef<HTMLTableCellElement>(null)
  const body = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    if (selected.current) selected.current.scrollIntoView({ block: 'center', inline: 'nearest' })
    else body.current?.scrollTo(0, 0)
  }, [mem?.offset, address])

  // A disabled button loses the focus, now or in the next frame. Keep it in the sheet, so that Escape still works.
  useEffect(() => {
    const focused = document.activeElement
    if (focused === document.body || focused?.matches(':disabled')) sheet.current?.focus()
  }, [offset])

  function show(target: number | null, start: number): void {
    setInvalid(false)
    setDraft(target === null ? '' : target.toString(16))
    setAddress(target)
    setOffset(start)
    if (target === address) selected.current?.scrollIntoView({ block: 'center', inline: 'nearest' })
  }

  const digits = Math.ceil((mem?.dataBits ?? 8) / 4)
  const hex = (n: number): string => n.toString(16).padStart(Math.ceil((mem?.addrBits ?? 8) / 4), '0')
  const columns = Math.min(digits > 8 ? 4 : 8, mem?.size ?? 8)
  const rows: string[][] = []
  if (mem) for (let i = 0; i < mem.words.length; i += columns) rows.push(mem.words.slice(i, i + columns))
  return (
    <div className="sheet-backdrop" onPointerDown={close} onKeyDown={(e) => {
      if (e.key !== 'Escape') return
      e.preventDefault() // Escape must not also stop the simulation.
      close()
    }}>
      <div className="sheet memory-sheet" role="dialog" tabIndex={-1} ref={sheet} aria-label={t('memoryTitle', mem?.label ?? '')} onPointerDown={(e) => e.stopPropagation()}>
        <header>
          <h2>{t('memoryTitle', mem?.label ?? '')}</h2>
          <span className="muted small">{mem && `${mem.size} × ${mem.dataBits} Bit`}</span>
          <span className="spacer" />
          <button type="button" className="icon-button" aria-label={t('close')} onClick={close} ref={closeButton} autoFocus>
            <CloseIcon />
          </button>
        </header>
        {mem ? (
          <>
            <form className="memory-nav" onSubmit={(e) => {
              e.preventDefault()
              const text = draft.trim()
              const target = Number.parseInt(text, 16)
              if (!/^(?:0x)?[0-9a-f]+$/i.test(text) || target >= mem.size) return setInvalid(true)
              input.current?.focus()
              show(target, target - target % mem.pageSize)
            }}>
              <label htmlFor="memory-address">{t('address')} (hex)</label>
              <input id="memory-address" ref={input} className="mono" autoFocus spellCheck={false} placeholder={hex(0)}
                value={draft} aria-invalid={invalid} onChange={(e) => { setDraft(e.target.value); setInvalid(false) }} />
              <button type="submit">{t('memoryGo')}</button>
              <span className="spacer" />
              {mem.size > mem.pageSize && (
                <>
                  <button type="button" aria-label={t('memoryPrevious')} disabled={offset === 0}
                    onClick={() => show(null, offset - mem.pageSize)}>←</button>
                  <span className="mono">{hex(mem.offset)} – {hex(mem.offset + mem.words.length - 1)}</span>
                  <button type="button" aria-label={t('memoryNext')} disabled={offset + mem.pageSize >= mem.size}
                    onClick={() => show(null, offset + mem.pageSize)}>→</button>
                </>
              )}
            </form>
            {invalid && <div role="alert">{t('memoryInvalid', hex(mem.size - 1))}</div>}
            <div className="panel-body" ref={body} aria-busy={offset !== mem.offset}>
              <table className="data-table memory" hidden={offset !== mem.offset}>
                <thead>
                  <tr>
                    <th>{t('address')}</th>
                    {Array.from({ length: columns }, (_, i) => <th key={i}>+{i}</th>)}
                  </tr>
                </thead>
                <tbody>
                  {rows.map((row, i) => {
                    const base = mem.offset + i * columns
                    return (
                      <tr key={base}>
                        <th scope="row">{hex(base)}</th>
                        {row.map((word, j) => (
                          <td key={j} className={word === '0' ? 'mono zero' : 'mono'} title={hex(base + j)}
                            ref={base + j === address ? selected : null} aria-current={base + j === address || undefined}>
                            {word.padStart(digits, '0')}
                          </td>
                        ))}
                      </tr>
                    )
                  })}
                </tbody>
              </table>
            </div>
          </>
        ) : <p className="panel-empty" role="status">{t(mem === null ? 'memoryUnavailable' : 'memoryLoading')}</p>}
      </div>
    </div>
  )
}
