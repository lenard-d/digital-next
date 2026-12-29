import { useEffect, useRef } from 'react'
import { t } from '../../../shared/i18n'
import { ChevronIcon } from '../shell/Icon'
import './tableEdits.css'

type Props = {
  canUndo?: boolean
  canRedo?: boolean
  call: (method: string, params?: Record<string, unknown>) => void
}

export function TableEdits({ canUndo, canRedo, call }: Props): React.JSX.Element {
  const panel = useRef<HTMLDivElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)

  function apply(action: string): void {
    if (trigger.current?.closest('.analysis')?.querySelector('.analysis-body[inert]')) return
    if (panel.current?.matches(':popover-open')) {
      panel.current.hidePopover()
      trigger.current?.focus()
    }
    if (action === 'undo' || action === 'redo') {
      if (action === 'undo' ? canUndo : canRedo) call('table.' + action)
    } else call('table.modify', { action })
  }

  useEffect(() => {
    const history = (e: Event): void => apply((e as CustomEvent<string>).detail)
    // Escape can arrive before the popover has moved focus from its trigger.
    const escape = (e: KeyboardEvent): void => {
      if (e.key !== 'Escape' || !panel.current?.matches(':popover-open')) return
      e.preventDefault()
      e.stopPropagation()
      panel.current.hidePopover()
      trigger.current?.focus()
    }
    window.addEventListener('keydown', escape, true)
    window.addEventListener('dn-table-history', history)
    return () => {
      window.removeEventListener('keydown', escape, true)
      window.removeEventListener('dn-table-history', history)
    }
  })

  return (
    <>
      <button type="button" ref={trigger} popoverTarget="table-edits" className="table-edit-trigger">
        {t('menuEdit')} <ChevronIcon open />
      </button>
      <div id="table-edits" popover="auto" ref={panel} role="group" aria-label={t('menuEdit')}
        onToggle={(e) => {
          if (e.currentTarget.matches(':popover-open')) e.currentTarget.querySelector<HTMLButtonElement>('button:enabled')?.focus()
        }}
        onKeyDown={(e) => {
          if (e.key !== 'ArrowUp' && e.key !== 'ArrowDown') return
          e.preventDefault()
          const items = Array.from(e.currentTarget.querySelectorAll<HTMLButtonElement>('button:enabled'))
          const i = items.findIndex((button) => button === document.activeElement)
          items[(i + (e.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length]?.focus()
        }}>
        <button type="button" disabled={!canUndo} onClick={() => apply('undo')}>{t('undo')}</button>
        <button type="button" disabled={!canRedo} onClick={() => apply('redo')}>{t('redo')}</button>
        <div className="muted small">{t('allOutputs')}</div>
        <button type="button" onClick={() => apply('invert')}>{t('invertOutputs')}</button>
        {['0', '1'].map((v) => (
          <button type="button" key={v} onClick={() => apply('x' + v)}>{t('replaceX', v)}</button>
        ))}
        {['0', '1', 'x'].map((v) => (
          <button type="button" key={v} onClick={() => apply(v)}>{t('fillOutputs', v)}</button>
        ))}
      </div>
    </>
  )
}
