import { useState } from 'react'
import { useStore } from '../store'
import { t } from '../../../shared/i18n'

/** A small sheet that asks for one line of text. */
export function PromptSheet(): React.JSX.Element | null {
  const prompt = useStore((s) => s.prompt)
  const [value, setValue] = useState(prompt?.value ?? '')
  const [busy, setBusy] = useState(false)
  if (!prompt) return null
  const close = (): void => useStore.setState({ prompt: null })
  const submit = async (): Promise<void> => {
    if (busy) return
    const answer = prompt.onSubmit(value)
    if (!answer) return close()
    setBusy(true)
    const done = await answer
    setBusy(false)
    // The user can have closed this sheet and opened another one.
    if (done && useStore.getState().prompt === prompt) close()
  }
  return (
    <div className="sheet-backdrop" onPointerDown={close}>
      <div className="sheet prompt-sheet" role="dialog" tabIndex={-1} aria-label={prompt.title} onPointerDown={(e) => e.stopPropagation()}>
        <header>
          <h2>{prompt.title}</h2>
        </header>
        <div className="order-body">
          <label htmlFor="dn-prompt">{prompt.label}</label>
          <input
            id="dn-prompt"
            autoFocus
            value={value}
            readOnly={busy}
            spellCheck={false}
            onChange={(e) => setValue(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter') void submit()
              if (e.key === 'Escape') close()
              e.stopPropagation()
            }}
          />
          <div className="sheet-actions">
            <button type="button" onClick={close}>{t('cancel')}</button>
            <button type="button" className="primary" disabled={busy} onClick={() => void submit()}>{t('apply')}</button>
          </div>
        </div>
      </div>
    </div>
  )
}
