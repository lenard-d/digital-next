import { useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { t } from '../../../shared/i18n'
import { core, dn } from '../api'
import { edit, run, settled } from '../actions'
import type { AttrInfo } from '../protocol'
import { activeDoc, toast } from '../store'
import './memoryFiles.css'

type Target = NonNullable<AttrInfo['memory']>
const hex = { name: 'Digital HEX', extensions: ['hex'] }

async function chooseFile(save: boolean): Promise<string | null> {
  if (save) return dn.saveDialog({ defaultPath: 'memory.hex', filters: [hex] })
  const paths: string[] = await dn.openDialog({
    single: true,
    filters: [{ name: 'HEX, BIN', extensions: ['hex', 'bin'] }, { name: t('binaryData'), extensions: ['*'] }],
  })
  return paths[0] ?? null
}

function current(target: Target): boolean {
  const d = activeDoc()
  return d?.id === target.docId && !d.sim && d.snapshot.version === target.revision
    && d.selection.elements.length === 1 && d.selection.elements[0] === target.element && !d.selection.wires.length
}

/** Keep the file choice bound to the displayed part, even while a dialog is open. */
export function MemoryFiles({ target, children }: { target?: Target; children: ReactNode }): React.JSX.Element {
  const field = useRef<HTMLFieldSetElement>(null)
  const [busy, setBusy] = useState(false)
  const [orderFor, setOrderFor] = useState<string | null>(null)
  const [error, setError] = useState('')
  useLayoutEffect(() => {
    setOrderFor(null)
    setError('')
  }, [target?.revision])
  if (!target) return <>{children}</>

  // Leaving the text field submits an edit. Wait for its version before opening a file dialog.
  function choose(save: boolean): void {
    void settled().then(() => {
      // The inspector refresh can arrive after the edit has updated the document.
      const doc = activeDoc()
      if (!field.current || !target || !doc) return
      const part = { ...target, revision: doc.snapshot.version }
      if (!current(part)) return toast(t('memoryChanged'), 'error')
      run(transfer(part, save))
    })
  }

  async function transfer(part: Target, save: boolean, bigEndian?: boolean): Promise<void> {
    if (busy) return
    const draft = field.current?.querySelector('textarea')
    if (draft?.getAttribute('aria-invalid') === 'true') return setError(t('memoryDraft'))
    // An overflowing word is rejected before the core can update the stored data.
    if (draft && /[1-9a-f][0-9a-f]{16}/i.test(draft.value)) return setError(t('memoryWidth', part.bits))
    setError('')
    setBusy(true)
    try {
      const path = orderFor ?? await chooseFile(save)
      if (!path) return
      if (!field.current || !current(part)) return toast(t('memoryChanged'), 'error')
      setOrderFor(null)
      const params = { element: part.element, revision: part.revision, path }
      if (save) {
        await core('doc.saveMemory', { docId: part.docId, ...params })
        toast(t('savedTo', path.split(/[\\/]/).pop()!))
      } else {
        try {
          await edit('doc.loadMemory', { ...params, bigEndian })
        } catch (e) {
          if (e instanceof Error && e.message === 'memoryOrder') return setOrderFor(path)
          throw e
        }
      }
    } catch (e) {
      const code = e instanceof Error ? e.message : ''
      switch (code) {
        case 'memorySize':
        case 'memoryFormat':
        case 'memoryExtension':
        case 'memoryChanged':
        case 'memoryWidth':
          setError(t(code, part.bits))
          break
        default:
          setError(t(save ? 'memoryWrite' : 'memoryRead'))
      }
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      <fieldset className="memory-data" disabled={busy || !!orderFor} ref={field}>
        {children}
      </fieldset>
      {orderFor ? (
        <div className="memory-order" role="group" aria-label={t('byteOrder')}
          onKeyDown={(e) => { if (e.key === 'Escape') { e.stopPropagation(); setOrderFor(null) } }}>
          <span>{t('byteOrder')}</span>
          <button type="button" disabled={busy} autoFocus onClick={() => run(transfer(target, false, false))}>{t('lowByte')}</button>
          <button type="button" disabled={busy} onClick={() => run(transfer(target, false, true))}>{t('highByte')}</button>
          <button type="button" disabled={busy} onClick={() => setOrderFor(null)}>{t('cancel')}</button>
        </div>
      ) : (
        <div className="memory-files">
          <button type="button" disabled={busy} onClick={() => choose(false)}>{t('loadData')}</button>
          <button type="button" disabled={busy} onClick={() => choose(true)}>{t('saveData')}</button>
        </div>
      )}
      {error && <span className="memory-file-error" role="alert">{error}</span>}
      {target.preload && <p className="inspector-note">{t('startupData')}</p>}
    </>
  )
}
