import { useEffect, useRef, useState } from 'react'
import { t } from '../../../shared/i18n'
import type { Pt } from '../canvas/geometry'
import type { Note } from '../protocol'

type Props = {
  initial: Note; target: Pt; busy: boolean; failure: string
  close: () => void; apply: (note: Note) => void; copy: (note: Note) => void; remove?: () => void
}

/** True while a note is edited. The editor then says why a menu command, closing or opening a file does nothing. */
export function blockedByNote(): boolean {
  const editor = document.querySelector('dialog.note-editor[open]')
  editor?.dispatchEvent(new Event('blocked'))
  return !!editor
}

/** The fields are locked while `busy`, because the answer closes the editor and would drop newer text. */
export function NoteEditor({ initial, target, busy, failure, close, apply, copy, remove }: Props): React.JSX.Element {
  const dialog = useRef<HTMLDialogElement>(null)
  const [note, setNote] = useState(initial)
  const [blocked, setBlocked] = useState(false)
  useEffect(() => {
    const el = dialog.current!
    el.addEventListener('blocked', () => setBlocked(true))
    el.showModal()
    el.querySelector('textarea')?.focus()
    return () => el.close()
  }, [])
  function position(point: Pt, arrow: boolean): React.JSX.Element {
    return <fieldset><legend>{arrow ? t('noteArrow') : t('notePosition')}</legend>
      {(['x', 'y'] as const).map((axis) => <label key={axis}>{axis.toUpperCase()}
        <input type="number" readOnly={busy} required min={-10000000} max={10000000} defaultValue={point[axis]}
          onChange={(e) => {
            const value = e.currentTarget.valueAsNumber
            const next = { ...point, [axis]: value }
            setNote(arrow ? { ...note, arrow: next } : { ...note, ...next })
          }} />
      </label>)}
    </fieldset>
  }
  return (
    <dialog ref={dialog} role="dialog" className="sheet note-editor" aria-labelledby="note-title"
      onCancel={(e) => { e.preventDefault(); if (!busy) close() }}>
      <header><h2 id="note-title">{remove ? t('editNote') : t('addNote')}</h2></header>
      <form className="order-body" onSubmit={(e) => {
        e.preventDefault()
        if (note.text.trim()) apply(note)
      }}>
        <label>{t('noteText')}<textarea readOnly={busy} required rows={3} maxLength={2000} value={note.text}
          onChange={(e) => setNote({ ...note, text: e.target.value })} /></label>
        {position(note, false)}
        <label><input type="checkbox" disabled={busy} checked={!!note.arrow}
          onChange={(e) => setNote({ ...note, arrow: e.target.checked ? target : undefined })} /> {t('noteArrow')}</label>
        {note.arrow && position(note.arrow, true)}
        <p>{t('notesHelp')}</p>
        {blocked && <div role="alert">{t('noteBlocks')}</div>}
        {failure && <div role="alert">{failure}</div>}
        <div className="sheet-actions">
          {remove && <button type="button" disabled={busy} onClick={remove}>{t('delete')}</button>}
          {remove && <button type="button" disabled={busy || !note.text.trim()} onClick={(e) => {
            if (e.currentTarget.form?.reportValidity()) copy(note)
          }}>{t('copy')}</button>}
          <button type="button" disabled={busy} onClick={close}>{t('cancel')}</button>
          <button className="primary" disabled={busy || !note.text.trim()}>{t('apply')}</button>
        </div>
      </form>
    </dialog>
  )
}
