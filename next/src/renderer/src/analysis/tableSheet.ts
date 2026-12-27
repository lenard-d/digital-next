import { core, dn } from '../api'
import { toast, useStore } from '../store'
import type { TruthTableResult } from '../protocol'
import { t } from '../../../shared/i18n'

/**
 * The truth table sheet: open, edit, save and close its table. Only one sheet is open at a time.
 * The view is in AnalysisView; the table itself lives in the sidecar.
 */

export type SheetMode = 'circuit' | 'new' | 'expression' | 'table'
export type Table = TruthTableResult & { tableId: number }

/** The table in the open sheet. It has unsaved changes while the two counters differ. */
let current: { tableId: number; edits: number; savedEdits: number } | null = null

/** Opens the sheet with its own table. A sheet with unsaved changes asks first. */
export async function openTableSheet(mode: SheetMode, load?: () => Promise<Table>): Promise<void> {
  if (!(await confirmCloseTable())) return
  const analysisTable = load ? await load() : null
  useStore.setState((s) => ({ analysisOpen: mode, analysisTable, analysisSession: s.analysisSession + 1 }))
}

export function hideTableSheet(): void {
  useStore.setState({ analysisOpen: null, analysisTable: null })
}

export async function closeTableSheet(): Promise<void> {
  if (await confirmCloseTable()) hideTableSheet()
}

/** Called by the view when its table is loaded. Returns the function that ends the session. */
export function startTableSession(tableId: number): () => void {
  current = { tableId, edits: 0, savedEdits: 0 }
  return () => {
    current = null
    void core('table.close', { tableId })
  }
}

export async function editTable(method: string, params: Record<string, unknown>): Promise<Table> {
  if (!current) throw new Error(t('tableTitle'))
  current.edits++
  return core<Table>(method, { tableId: current.tableId, ...params })
}

/** Saves the table as a .tru file. Returns false if the user cancels. */
export async function saveTable(): Promise<boolean> {
  const table = current
  if (!table) return false
  const path = (await dn.saveDialog({ defaultPath: 'Tabelle.tru', filters: [{ name: 'Truth table', extensions: ['tru'] }] })) as string | null
  if (!path) return false
  // The file contains the edits sent until now. Later ones stay unsaved.
  const edits = table.edits
  await core('table.save', { tableId: table.tableId, path })
  table.savedEdits = edits
  toast(t('savedTo', path.split(/[\\/]/).pop()!))
  return true
}

/** Asks to save unsaved changes. Returns false if the user cancels. */
export async function confirmCloseTable(): Promise<boolean> {
  if (!current || current.edits === current.savedEdits) return true
  const answer = (await dn.unsavedDialog(t('tableTitle'))) as 'save' | 'cancel' | 'discard'
  if (answer === 'save') return saveTable()
  return answer === 'discard'
}
