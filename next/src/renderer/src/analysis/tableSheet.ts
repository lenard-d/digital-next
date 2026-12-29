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
let current: { table: Table; tableId: number; edits: number; savedEdits: number; lost?: boolean } | null = null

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

/** Called by the view when its table is loaded. Replaces an earlier table of the same sheet. */
export function startTableSession(table: Table): void {
  endTableSession()
  current = { table, tableId: table.tableId, edits: 0, savedEdits: 0 }
}

export function endTableSession(): void {
  if (current) discardTable(current.tableId)
  current = null
}

/** Removes a table from the core. */
export function discardTable(tableId: number): void {
  void core('table.close', { tableId })
}

/** True if the user has changed the table since it was loaded, also if the change is saved. */
export const tableHasEdits = (): boolean => current !== null && current.edits > 0

export async function editTable(method: string, params: Record<string, unknown>): Promise<Table> {
  if (!current) throw new Error(t('tableTitle'))
  const session = current
  session.edits++
  session.table = await core<Table>(method, { tableId: session.tableId, ...params })
  return session.table
}

/**
 * The core has stopped. Returns true if the table has to be restored now. Without edits nothing can be lost:
 * the table of a circuit is loaded again with its circuit, any other table must be opened again.
 */
export function loseTable(): boolean {
  if (!current || !tableHasEdits() || current.lost) return false
  current.lost = true
  return true
}

/** Gives the table to the new process of the core after a crash. */
export async function restoreTable(): Promise<void> {
  const session = current!
  const { tableId, inputs, outputs, rows, rowsTotal } = session.table
  // The interface has only the first rows of a very large table.
  if (rows.length < rowsTotal) throw new Error(t('restoreFailed', t('tableTitle')))
  session.table = await core<Table>('table.restore', { tableId, inputs, outputs, rows })
  if (current === session) window.dispatchEvent(new CustomEvent('dn-table-restored', { detail: session.table }))
  session.lost = false
}

/** Saves the table as a .tru file. Returns false if the user cancels. */
export async function saveTable(): Promise<boolean> {
  const path = (await dn.saveDialog({ defaultPath: 'Tabelle.tru', filters: [{ name: 'Truth table', extensions: ['tru'] }] })) as string | null
  // Read after the dialog, because a table without edits can be loaded again in the meantime.
  const table = current
  if (!path || !table) return false
  // The file contains the edits sent until now. Later ones stay unsaved.
  const edits = table.edits
  if (table.lost) await restoreTable()
  await core('table.save', { tableId: table.tableId, path })
  table.savedEdits = edits
  toast(t('savedTo', path.split(/[\\/]/).pop()!))
  return true
}

/** Writes the table in another format. */
export async function exportTable(format: string, path: string): Promise<void> {
  if (!current) return
  await core('table.export', { tableId: current.tableId, format, path })
  toast(t('exported', path.split(/[\\/]/).pop()!))
}

/** Asks to save unsaved changes. Returns false if the user cancels. */
export async function confirmCloseTable(): Promise<boolean> {
  if (!current || current.edits === current.savedEdits) return true
  const answer = (await dn.unsavedDialog(t('tableTitle'))) as 'save' | 'cancel' | 'discard'
  if (answer === 'save') return saveTable()
  return answer === 'discard'
}
