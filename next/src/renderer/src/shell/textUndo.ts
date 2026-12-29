/**
 * Text undo and redo of the browser work for the whole window. With nothing left to undo in a sheet,
 * they would change a field behind it. The browser names the field first, so this can be stopped.
 */
export function keepTextUndoInSheet(): () => void {
  const guard = (e: InputEvent): void => {
    if (e.inputType !== 'historyUndo' && e.inputType !== 'historyRedo') return
    const sheet = document.activeElement?.closest('[role="dialog"]')
    if (sheet && !sheet.contains(e.target as Node)) e.preventDefault()
  }
  window.addEventListener('beforeinput', guard, true)
  return () => window.removeEventListener('beforeinput', guard, true)
}
