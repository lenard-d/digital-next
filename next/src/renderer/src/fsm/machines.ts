import { core, dn } from '../api'
import { autoSaves, toast, useStore, type MachineTab } from '../store'
import type { Fsm } from '../protocol'
import { openTableSheet, type Table } from '../analysis/tableSheet'
import { t } from '../../../shared/i18n'
import { answerInTime, closeTabs, hasPendingEdit, trackEdit } from '../tabEdits'
import type { Outdated } from '../protocol'
import { restoreMachine } from '../recovery'

/**
 * State machines (.fsm) in their own tabs: open, edit, save and close.
 * The editor view is in FsmEditor; the FSM model lives in the sidecar.
 */

let nextTabId = -1

/** Tab title: the file name with its ".fsm" ending, so machines and circuits are easy to tell apart. */
export function machineTitle(m: MachineTab): string {
  return m.fsm.file ? (m.fsm.file.split(/[\\/]/).pop() ?? m.fsm.file) : `${t('fsmUntitled')}.fsm`
}

/** Opens a state machine file in a new tab, or a new empty machine for null. An open file only gets activated. */
export async function openMachine(path: string | null): Promise<void> {
  const st = useStore.getState()
  const open = path && st.machines.find((m) => m.fsm.file === path)
  if (open) return st.set({ activeId: open.id })
  const fsm = await core<Fsm>(path ? 'fsm.open' : 'fsm.new', path ? { path } : {})
  st.addMachine({ id: nextTabId--, fsm, view: { x: 400, y: 300, scale: 0.8 }, fit: !!path })
  if (path) await dn.addRecent(path)
}

/** Runs a sidecar call that changes the machine and shows the result. Returns false if it was refused. */
export async function machineCall(m: MachineTab, method: string, params: Record<string, unknown> = {}): Promise<boolean> {
  const changed = await trackEdit(m.id, async () => {
    const fsm = await core<Fsm | Outdated>(method, { fsmId: m.fsm.fsmId, version: m.fsm.version, ...params })
    if ('outdated' in fsm) {
      toast(t('editOutdated'), 'error')
      return false
    }
    useStore.getState().setMachine(m.id, () => ({ fsm }))
    return true
  })
  return changed === true
}

export const machineEdit = (m: MachineTab, op: string, params: Record<string, unknown>): Promise<boolean> =>
  machineCall(m, 'fsm.edit', { op, ...params })

export async function saveMachine(m: MachineTab, as = false): Promise<boolean> {
  let path = m.fsm.file
  if (!path || as) {
    path = (await dn.saveDialog({ defaultPath: path ?? `${t('fsmUntitled')}.fsm`, filters: [{ name: 'FSM', extensions: ['fsm'] }] })) as string | null
    if (!path) return false
    if (!path.toLowerCase().endsWith('.fsm')) path += '.fsm'
  }
  if (useStore.getState().machines.find((x) => x.id === m.id)?.lost) await restoreMachine(m)
  const fsm = await core<Fsm>('fsm.save', { fsmId: m.fsm.fsmId, path })
  useStore.getState().setMachine(m.id, () => ({ fsm }))
  await dn.addRecent(path)
  toast(t('savedTo', path.split(/[\\/]/).pop()!))
  return true
}

/**
 * Saves a state machine to its own file without a dialog or message. Used by auto save.
 * Returns 'conflict' and writes nothing if another program changed or deleted the file.
 */
export async function writeMachine(m: MachineTab): Promise<'saved' | 'conflict'> {
  if (!m.fsm.file) throw new Error(t('fsmUntitled'))
  const r = await core<Fsm | { conflict: true }>('fsm.save', { fsmId: m.fsm.fsmId, path: m.fsm.file, ifUnchanged: true })
  if ('conflict' in r) return 'conflict'
  useStore.getState().setMachine(m.id, () => ({ fsm: r }))
  return 'saved'
}

/**
 * Asks to save unsaved changes. Returns false if the user cancels.
 * With auto save on, a file is saved without the question; if that fails or takes too long, the question comes.
 */
export async function confirmCloseMachine(m: MachineTab): Promise<boolean> {
  const pending = hasPendingEdit(m.id)
  if (!m.fsm.modified && !pending) return true
  if (!pending && autoSaves(m.fsm.file) && (await answerInTime(writeMachine(m).catch(() => null))) === 'saved') return true
  useStore.setState({ activeId: m.id })
  const answer = (await dn.unsavedDialog(machineTitle(m))) as 'save' | 'cancel' | 'discard'
  if (answer === 'cancel') return false
  if (answer === 'save') return saveMachine(m)
  return true
}

export async function closeMachine(m: MachineTab): Promise<void> {
  await closeTabs([m.id], async () => {
    const latest = useStore.getState().machines.find((x) => x.id === m.id)
    if (latest && !(await confirmCloseMachine(latest))) return false
    // The tab goes first, so it also closes when the core does not answer.
    useStore.getState().removeMachine(m.id)
    await core('fsm.close', { fsmId: m.fsm.fsmId })
    return true
  })
}

/** Shows the transition table; from there the circuit can be created. */
export async function machineToTable(m: MachineTab): Promise<void> {
  await openTableSheet('table', () => core<Table>('fsm.table', { fsmId: m.fsm.fsmId }))
}

/** Asks the visible editor to add a state in a free spot; only it knows the visible area. */
export function requestAddState(): void {
  window.dispatchEvent(new CustomEvent('dn-fsm-add-state'))
}
