import { core } from './api'
import { applySnapshot, docTitle } from './actions'
import { loseTable, restoreTable } from './analysis/tableSheet'
import { machineTitle } from './fsm/machines'
import type { Fsm, Snapshot } from './protocol'
import { toast, useStore, type DocState, type MachineTab } from './store'
import { t } from '../../shared/i18n'

/**
 * After a crash the new process of the core knows no tab. Each tab has the unsaved content of its circuit
 * or state machine, so the core can open it again with the same id. The undo steps are gone.
 */

/** How often the core has stopped. An answer from before the last stop does not count. */
let stops = 0

export async function restoreDoc(d: DocState): Promise<void> {
  const asked = stops
  const { file, fileHash, unsaved, version } = d.snapshot
  const s = await core<Snapshot>('doc.restore', { docId: d.id, file, fileHash, unsaved, version, label: t('unsavedChanges') })
  useStore.getState().setDoc(d.id, () => ({ lost: asked !== stops }))
  // Wires can have other numbers now. The core refuses the old ones too.
  useStore.getState().setDoc(d.id, (x) => ({ selection: { ...x.selection, wires: [] } }))
  applySnapshot(s)
}

export async function restoreMachine(m: MachineTab): Promise<void> {
  const asked = stops
  const { fsmId, file, fileHash, unsaved, version } = m.fsm
  const fsm = await core<Fsm>('fsm.restore', { fsmId, file, fileHash, unsaved, version })
  useStore.getState().setMachine(m.id, () => ({ fsm, lost: asked !== stops }))
}

/**
 * Called when the core has stopped. A tab that is still lost from an earlier stop can be the reason for this
 * one, so only Save tries it again. Otherwise the core could stop and start without end.
 */
export async function restoreTabs(): Promise<void> {
  stops++
  const { docs, machines } = useStore.getState()
  useStore.setState({
    docs: docs.map((d) => ({ ...d, sim: null, lost: true })),
    machines: machines.map((m) => ({ ...m, lost: true })),
  })
  const tabs = [
    ...docs.filter((d) => !d.lost).map((d) => ({ title: docTitle(d), done: restoreDoc(d) })),
    ...machines.filter((m) => !m.lost).map((m) => ({ title: machineTitle(m), done: restoreMachine(m) })),
    ...(loseTable() ? [{ title: t('tableTitle'), done: restoreTable() }] : []),
  ]
  const results = await Promise.allSettled(tabs.map((x) => x.done))
  const failed = tabs.filter((_, i) => results[i].status === 'rejected').map((x) => x.title)
  if (failed.length) toast(t('restoreFailed', failed.join(', ')), 'error')
  else if (tabs.length) toast(t('restored'))
}
