import { useRef, useState } from 'react'
import { t } from '../../../shared/i18n'
import { edit } from '../actions'
import { toWorld, type Pt, type View } from '../canvas/geometry'
import type { Note, Snapshot } from '../protocol'
import { NoteEditor } from './NoteEditor'
import './notes.css'

type Props = { snapshot: Snapshot; view: View; size: { w: number; h: number }; running: boolean }
// `before` holds the notes that an edit starts from. The core refuses the edit if they changed since.
type Drag = { before: Note[]; index: number; start: Pt; arrow: boolean; preview?: Note }

/** The keys act on the circuit again. A button of the notes would keep them. */
const focusCanvas = (): void => void window.dispatchEvent(new CustomEvent('dn-view', { detail: 'focusCanvas' }))

export function CircuitNotes({ snapshot, view, size, running }: Props): React.JSX.Element | null {
  const notes = snapshot.notes ?? []
  const [busy, setBusy] = useState(false)
  const [draft, setDraft] = useState<{ index: number; note: Note; before: Note[] }>()
  const [drag, setDrag] = useState<Drag>()
  const [hidden, setHidden] = useState(false)
  const [failure, setFailure] = useState('')
  async function save(next: Note[], before: Note[]): Promise<void> {
    if (busy || running) return
    setBusy(true)
    setFailure('')
    try {
      const result = await edit('doc.notes', { notes: next, before })
      if (result) setDraft(undefined)
      else setFailure(t('notesConflict'))
    } catch {
      setFailure(t('notesError'))
    } finally {
      setBusy(false)
    }
  }

  function replace(index: number, note: Note, before: Note[]): void {
    const next = before.slice()
    next[index] = note
    void save(next, before)
  }
  function world(x: number, y: number): Pt {
    const p = toWorld(view, x, y)
    return { x: Math.round(p.x), y: Math.round(p.y) }
  }
  const left = (p: Pt): number => view.x + p.x * view.scale
  const top = (p: Pt): number => view.y + p.y * view.scale
  const locked = busy || running
  const moved = useRef(false)
  function handle(index: number, arrow: boolean): React.ButtonHTMLAttributes<HTMLButtonElement> {
    return {
      disabled: locked,
      onClick: (e) => {
        if (!e.detail || !moved.current) setDraft({ before: notes, index, note: notes[index] })
      },
      onPointerDown: (e) => {
        if (e.button !== 0) return
        moved.current = false
        e.currentTarget.setPointerCapture(e.pointerId)
        setDrag({ before: notes, index, arrow, start: { x: e.clientX, y: e.clientY } })
      },
      onPointerMove: (e) => {
        if (!drag || !e.currentTarget.hasPointerCapture(e.pointerId)) return
        const dx = e.clientX - drag.start.x
        const dy = e.clientY - drag.start.y
        if (!moved.current && Math.hypot(dx, dy) < 4) return
        moved.current = true
        const note = drag.before[drag.index]
        const base = drag.arrow && note.arrow ? note.arrow : note
        const p = world(left(base) + dx, top(base) + dy)
        setDrag({ ...drag, preview: drag.arrow ? { ...note, arrow: p } : { ...note, ...p } })
      },
      onPointerUp: () => {
        if (drag?.preview) replace(drag.index, drag.preview, drag.before)
        setDrag(undefined)
      },
      onLostPointerCapture: () => setDrag(undefined),
    }
  }

  if (running && !notes.length && !draft) return null
  const visible = hidden ? [] : notes.map((n, i) => drag?.index === i && drag.preview ? drag.preview : n)
  return (
    <div className="circuit-notes" onPointerDown={(e) => e.stopPropagation()} onPointerMove={(e) => e.stopPropagation()}
      onPointerUp={(e) => e.stopPropagation()} onDoubleClick={(e) => e.stopPropagation()}
      onKeyDown={(e) => e.stopPropagation()} onWheel={(e) => e.stopPropagation()} onContextMenu={(e) => e.stopPropagation()}>
      <svg width="100%" height="100%" aria-hidden="true">
        <defs><marker id="note-tip" orient="auto" markerWidth="7" markerHeight="7" refX="7" refY="3.5">
          <path d="M0 0 L7 3.5 L0 7 Z" fill="var(--accent)" />
        </marker></defs>
        {visible.map((n, i) => n.arrow && <line key={i} x1={left(n)} y1={top(n)} x2={left(n.arrow)} y2={top(n.arrow)}
          stroke="var(--accent)" strokeWidth="2" markerEnd="url(#note-tip)" />)}
      </svg>
      {visible.map((n, i) => (
        <div key={i}>
          <button {...handle(i, false)} className="note-label" style={{ left: left(n), top: top(n) }}>{n.text}</button>
          {n.arrow && !running && <button {...handle(i, true)} className="note-tip" aria-label={t('noteArrow') + ' ' + n.text}
            style={{ left: left(n.arrow), top: top(n.arrow) }} />}
        </div>
      ))}
      <div className="note-tools">
        {!running && <button disabled={busy || !snapshot.notes} onClick={() => {
          setHidden(false)
          setDraft({ before: notes, index: notes.length, note: { text: '', ...world(size.w / 2, size.h / 4) } })
        }}>{t('addNote')}</button>}
        {!!notes.length && <button onClick={() => {
          setHidden(!hidden)
          focusCanvas()
        }}>{hidden ? t('showNotes') : t('hideNotes')}</button>}
        {!snapshot.notes && <span role="alert">{t('notesError')}</span>}
        {!draft && failure && <span role="alert">{failure}</span>}
      </div>
      {draft && <NoteEditor initial={draft.note} target={world(size.w / 2, size.h / 2)} busy={busy} failure={failure}
        close={() => setDraft(undefined)} apply={(note) => replace(draft.index, note, draft.before)}
        remove={draft.index < draft.before.length ? () => void save(draft.before.filter((_, i) => i !== draft.index), draft.before) : undefined}
        copy={(note) => replace(draft.before.length, { ...note, x: note.x + 20, y: note.y + 40 }, draft.before)} />}
    </div>
  )
}
