import { core, CoreError, dn } from './api'
import { folderOf } from './folder'
import { activeDoc, applyFrame, autoSaves, cacheItems, EMPTY_SEL, toast, useStore, type DocState, type Selection } from './store'
import { answerInTime, closeTabs, hasPendingEdit, trackEdit } from './tabEdits'
import type { CpuRun, LibNode, Outdated, SimError, SimFrame, Snapshot, TestResults } from './protocol'
import { extractionError, extractionResult, t } from '../../shared/i18n'
import { confirmCloseMachine, openMachine } from './fsm/machines'
import { openTableSheet, type Table } from './analysis/tableSheet'
import { restoreDoc } from './recovery'

export function fileName(path: string | null): string {
  if (!path) return t('untitled')
  // The tab shows the name without ".dig"; the full path is in the tooltip.
  return (path.split(/[\\/]/).pop() ?? path).replace(/\.dig$/i, '')
}

export const docTitle = (d: DocState): string => fileName(d.snapshot.file)

function report(e: unknown): void {
  const msg = e instanceof CoreError || e instanceof Error ? e.message : String(e)
  toast(msg, 'error')
  if (e instanceof CoreError && e.detail) console.warn(e.detail)
}

const pending = new Set<Promise<unknown>>()

/** Runs an async action and reports errors as a toast. */
export function run(p: Promise<unknown>): void {
  pending.add(p)
  p.catch(report).finally(() => pending.delete(p))
}

/** Runs an edit like run(). Resolves to false if it was refused or failed; the user then sees why. */
export function accepted(edit: Promise<unknown>): Promise<boolean> {
  run(edit)
  return edit.then(Boolean, () => false)
}

/** Resolves when every action started with run() has finished and the result is drawn. */
export async function settled(): Promise<void> {
  while (pending.size) await Promise.allSettled([...pending])
  await new Promise((r) => requestAnimationFrame(r))
}

export async function loadLibrary(docId: number): Promise<void> {
  const library = await core<LibNode>('lib.tree', { docId })
  useStore.getState().setDoc(docId, () => ({ library }))
}

/** Moves the parts that were selected in `d` to a new file. Resolves to false if the user has to choose another name. */
export async function extractSubcircuit(d: DocState, name: string): Promise<boolean> {
  try {
    const result = await edit('doc.extract', {
      name: name.trim(), label: t('extractUndo', name.trim()), file: d.snapshot.file, ...d.selection,
    }, undefined, d)
    const message = result && extractionResult(result.kept ?? [], result.addedTunnels ?? false)
    if (message) toast(message)
    return true
  } catch (error) {
    const reason = error instanceof Error ? error.message : ''
    toast(extractionError(reason), 'error')
    return !/^extract(Invalid|Exists)/.test(reason)
  }
}

const TIDY_REFUSED = {
  UNCHANGED: 'tidyUnchanged',
  LOCKED: 'tidyLocked',
  TOO_LARGE: 'tidyTooLarge',
  MISSING_PART: 'tidyMissingPart',
  CONNECTIONS: 'tidyConnections',
} as const

/** Arranges the selected parts and wires, or all if nothing is selected. Says why if nothing changes. */
export async function tidy(d: DocState): Promise<void> {
  const result = await edit('doc.tidy', { ...d.selection, label: t('tidy') }, undefined, d)
  if (result?.notTidied) toast(t(TIDY_REFUSED[result.notTidied]))
}

export async function newDoc(): Promise<void> {
  // As in the original: a new circuit can use the circuits next to the open one.
  const folder = folderOf(activeDoc())
  const s = await core<Snapshot>('doc.new', { folder })
  useStore.getState().addDoc(s)
  useStore.getState().setDoc(s.docId, () => ({ folder }))
  useStore.setState({ panelOpen: false })
  await loadLibrary(s.docId)
}

export async function openPath(path: string): Promise<void> {
  const lower = path.toLowerCase()
  if (lower.endsWith('.fsm')) return openMachine(path)
  if (lower.endsWith('.tru')) return openTableSheet('table', () => core<Table>('table.open', { path }))
  const existing = useStore.getState().docs.find((d) => d.snapshot.file === path)
  if (existing) {
    useStore.setState({ activeId: existing.id })
    return
  }
  const s = await core<Snapshot>('doc.open', { path })
  useStore.getState().addDoc(s)
  await dn.addRecent(path)
  await loadLibrary(s.docId)
}

export async function openDialog(): Promise<void> {
  const paths = (await dn.openDialog()) as string[]
  for (const p of paths) await openPath(p)
}

/** Replaces the snapshot of a document after an edit. */
export function applySnapshot(s: Snapshot, selection?: Selection): void {
  const current = useStore.getState().docs.find((d) => d.id === s.docId)
  if (!current || current.snapshot.version > s.version) return
  cacheItems(s.elements)
  cacheItems(s.wires)
  useStore.getState().setDoc(s.docId, (d) => ({
    snapshot: s,
    // Removed or reordered parts: the selected indices can mean other parts.
    selection: selection ?? (s.numbering > d.snapshot.version ? EMPTY_SEL : followSelection(d.selection, s)),
    error: null,
  }))
}

/** The same parts and wires in a new snapshot. Returns the same object if the numbers stay. */
function followSelection(sel: Selection, s: Snapshot): Selection {
  const elements = sel.elements.filter((i) => i < s.elements.length)
  const wires = [...new Set(sel.wires.flatMap((i) => s.wireMap?.[i] ?? [i]))].filter((i) => i < s.wires.length)
  return String(elements) === String(sel.elements) && String(wires) === String(sel.wires) ? sel : { elements, wires }
}

/** Selections of new parts. The next new parts replace them, but not a selection that the user made. */
const newPartSelections = new WeakSet<Selection>()

/** Selects the parts that an insert added, unless the user selected something else since `sent`. */
function selectNewParts(docId: number, s: Snapshot, sent: Selection): Selection | undefined {
  const d = useStore.getState().docs.find((x) => x.id === docId)
  if (!d || (d.selection !== sent && !newPartSelections.has(d.selection))) return undefined
  // New parts are at the end.
  const selection = { elements: s.elements.map((_, i) => i).slice(d.snapshot.elements.length), wires: [] }
  newPartSelections.add(selection)
  return selection
}

/**
 * Sends an edit to the core and shows the result. The user can select something else before the
 * answer comes, and that stays selected.
 * Parts in `params` are indices. The version tells the core which circuit they belong to, and it
 * refuses them if an earlier edit has removed or reordered parts. The result is then null.
 */
export async function edit(method: string, params: Record<string, unknown>, selection?: Selection | 'newParts', d = activeDoc()): Promise<Snapshot | null> {
  if (!d) return null
  if (d.sim) {
    toast(t('editLocked'))
    return null
  }
  return trackEdit(d.id, async () => {
    const s = await core<Snapshot | Outdated | null>(method, { docId: d.id, version: d.snapshot.version, ...params })
    if (s && 'outdated' in s) {
      toast(t('editOutdated'), 'error')
      return null
    }
    if (s) applySnapshot(s, selection === 'newParts' ? selectNewParts(d.id, s, d.selection) : selection)
    return s
  })
}

export async function save(d: DocState | undefined = activeDoc(), as = false): Promise<boolean> {
  if (!d) return false
  let path = d.snapshot.file
  if (!path || as) {
    path = (await dn.saveDialog({ defaultPath: d.snapshot.file ?? `${d.folder ?? ''}${t('untitled')}.dig` })) as string | null
    if (!path) return false
    if (!path.toLowerCase().endsWith('.dig')) path += '.dig'
  }
  if (useStore.getState().docs.find((x) => x.id === d.id)?.lost) await restoreDoc(d)
  const s = await core<Snapshot>('doc.save', { docId: d.id, path })
  applySaved(s)
  await dn.addRecent(path)
  toast(t('savedTo', fileName(path)))
  // A new file is a new part, and another folder has other parts.
  if (path !== d.snapshot.file) await loadLibrary(d.id)
  return true
}

/** A save does not change the circuit, so a simulation error and its marks stay. */
function applySaved(s: Snapshot): void {
  const error = useStore.getState().docs.find((d) => d.id === s.docId)?.error
  applySnapshot(s)
  if (error) useStore.getState().setDoc(s.docId, () => ({ error }))
}

/**
 * Saves a document to its own file without a dialog or message. Used by auto save.
 * Returns 'conflict' and writes nothing if another program changed or deleted the file.
 */
export async function writeDoc(d: DocState): Promise<'saved' | 'conflict'> {
  if (!d.snapshot.file) throw new Error(t('untitled'))
  const r = await core<Snapshot | { conflict: true }>('doc.save', { docId: d.id, path: d.snapshot.file, ifUnchanged: true })
  if ('conflict' in r) return 'conflict'
  applySaved(r)
  return 'saved'
}

/**
 * Asks to save unsaved changes. Returns false if the user cancels.
 * With auto save on, a file is saved without the question; if that fails or takes too long, the question comes.
 */
export async function confirmClose(d: DocState): Promise<boolean> {
  const pending = hasPendingEdit(d.id)
  if (!d.snapshot.modified && !pending) return true
  if (!d.sim && !pending && autoSaves(d.snapshot.file) && (await answerInTime(writeDoc(d).catch(() => null))) === 'saved') return true
  useStore.setState({ activeId: d.id })
  const answer = (await dn.unsavedDialog(docTitle(d))) as 'save' | 'cancel' | 'discard'
  if (answer === 'cancel') return false
  if (answer === 'save') return save(d)
  return true
}

export async function closeDoc(d: DocState | undefined = activeDoc()): Promise<void> {
  if (!d) return
  await closeTabs([d.id], async () => {
    const latest = useStore.getState().docs.find((x) => x.id === d.id)
    if (latest && !(await confirmClose(latest))) return false
    // The tab goes first, so it also closes when the core does not answer.
    useStore.getState().removeDoc(d.id)
    await core('doc.close', { docId: d.id })
    return true
  })
}

export async function closeAll(): Promise<boolean> {
  return closeTabs(useStore.getState().tabOrder, async () => {
    // A question can stay open for long. Read each tab after it, because a late answer can have changed the tab.
    const { docs, machines } = useStore.getState()
    for (const { id } of docs) {
      const d = useStore.getState().docs.find((x) => x.id === id)
      if (d && !(await confirmClose(d))) return false
    }
    for (const { id } of machines) {
      const m = useStore.getState().machines.find((x) => x.id === id)
      if (m && !(await confirmCloseMachine(m))) return false
    }
    return true
  })
}

/**
 * Restores the circuit as it was on disk when it was opened. It is an edit like any
 * other, so undo brings the changes back and auto save writes it.
 */
export async function revertToOpened(): Promise<void> {
  if (!activeDoc()?.snapshot.canRevert) return
  if (await edit('doc.revert', { label: t('revertToOpened') })) toast(t('reverted'))
}

export async function undo(): Promise<void> {
  await edit('doc.undo', {}, EMPTY_SEL)
}

export async function redo(): Promise<void> {
  await edit('doc.redo', {}, EMPTY_SEL)
}

export async function deleteSelection(): Promise<void> {
  const d = activeDoc()
  if (!d || (d.selection.elements.length === 0 && d.selection.wires.length === 0)) return
  await edit('doc.delete', d.selection, EMPTY_SEL)
}

export async function rotateSelection(): Promise<void> {
  const d = activeDoc()
  if (!d || (d.selection.elements.length === 0 && d.selection.wires.length === 0)) return
  await edit('doc.move', { ...d.selection, dx: 0, dy: 0, rot: 1 })
}

export async function nudgeSelection(dx: number, dy: number): Promise<void> {
  const d = activeDoc()
  if (!d || (d.selection.elements.length === 0 && d.selection.wires.length === 0)) return
  await edit('doc.move', { ...d.selection, dx, dy })
}

/**
 * The clipboard text of the selected parts and the version of the circuit that it comes from, or null
 * with a message. A core that is busy for long counts as a failure, so that a late answer does not
 * change the clipboard or start the delete of Cut.
 */
export async function copiedParts(d: DocState): Promise<{ text: string | null; version: number } | null> {
  const r = await answerInTime(core<{ text: string | null; version: number } | Outdated>('doc.copy', { docId: d.id, version: d.snapshot.version, ...d.selection }))
  if (r && 'text' in r) return r
  toast(t(r ? 'editOutdated' : 'coreBusy'), 'error')
  return null
}

export async function copySelection(cut = false): Promise<void> {
  const d = activeDoc()
  if (!d || (d.selection.elements.length === 0 && d.selection.wires.length === 0)) return
  const copy = await copiedParts(d)
  if (!copy?.text) return
  await dn.writeClipboard(copy.text)
  if (!cut) return toast(t('copied'))

  const source = useStore.getState().docs.find((doc) => doc.id === d.id)
  if (!source || source.sim) return
  await edit('doc.delete', { version: d.snapshot.version, copied: copy.version, ...d.selection }, EMPTY_SEL, source)
}

export function selectAll(): void {
  const d = activeDoc()
  if (!d) return
  useStore.getState().setDoc(d.id, () => ({
    selection: { elements: d.snapshot.elements.map((_, i) => i), wires: d.snapshot.wires.map((_, i) => i) },
  }))
}

/**
 * Pin numbering mode: gives an input or output the next number. The mode counts at once, so a second
 * quick click gets another number. A refused click gives its number back only if it was the last click of
 * this mode. Otherwise the number stays unused, because a later click already has the next one.
 */
export async function numberPin(element: number): Promise<void> {
  const wizard = useStore.getState().pinWizard
  if (!wizard) return
  const counted = { next: wizard.next + 1 }
  useStore.setState({ pinWizard: counted })
  if (await accepted(edit('edit.setPinNumber', { element, pin: String(wizard.next) }))) return
  useStore.setState((s) => (s.pinWizard === counted ? { pinWizard: { next: wizard.next } } : {}))
}

// ---------- simulation ----------

/** `cpu` runs the program of a CPU comparison until its first difference. */
export async function startSim(micro = false, cpu?: CpuRun): Promise<void> {
  const d = activeDoc()
  if (!d) return
  const r = await core<SimFrame | SimError>('sim.start', { docId: d.id, micro, cpu })
  if ('error' in r) {
    showSimError(d.id, r)
    return
  }
  // Without the old simulation, the frame starts a new run.
  useStore.getState().setDoc(d.id, () => ({ selection: EMPTY_SEL, error: null, sim: null }))
  applyFrame(r)
  if (cpu) return // its panel stays open
  // Circuits with a terminal or keyboard show their panel right away.
  if (r.io && r.io.length > 0) useStore.setState({ panelOpen: true, panelTab: 'io' })
  else if (r.displays && r.displays.length > 0) useStore.setState({ panelOpen: true, panelTab: 'displays' })
}

export async function stopSim(docId = activeDoc()?.id): Promise<void> {
  if (docId === undefined) return
  const d = useStore.getState().docs.find((x) => x.id === docId)
  if (!d?.sim) return
  const s = await core<Snapshot>('sim.stop', { docId })
  useStore.getState().setDoc(docId, () => ({ sim: null }))
  applySnapshot(s)
}

export function showSimError(docId: number, e: SimError): void {
  useStore.getState().setDoc(docId, () => ({
    error: { message: e.error, elements: e.errorElements, wires: e.errorWires },
  }))
}

export async function toggleSim(micro = false): Promise<void> {
  const d = activeDoc()
  if (!d) return
  if (d.sim) await stopSim(d.id)
  else await startSim(micro)
}

/**
 * Sends a request to a simulation run, by default to that of the active tab. Resolves to null if the run
 * has ended, also if it ended before the answer.
 */
export async function simCall(method: string, params: Record<string, unknown> = {}, run = activeDoc()?.sim?.run): Promise<unknown> {
  const find = (): DocState | undefined => useStore.getState().docs.find((d) => d.sim && d.sim.run === run)
  const d = find()
  if (!d) return null
  const r = await core<unknown>(method, { docId: d.id, ...params })
  if (!find()) return null
  if (r && typeof r === 'object' && 'docId' in (r as object)) applyFrame(r as SimFrame)
  return r
}

// ---------- tests ----------

export async function runTests(): Promise<void> {
  const d = activeDoc()
  if (!d) return
  const tests = await core<TestResults>('test.run', { docId: d.id })
  useStore.getState().setDoc(d.id, () => ({ tests }))
  useStore.setState({ panelOpen: true, panelTab: 'tests' })
}

export function rememberElement(name: string): void {
  useStore.setState((s) => ({ recentElements: [name, ...s.recentElements.filter((n) => n !== name)].slice(0, 8) }))
}

/** Reloads documents whose file changed on disk and that have no unsaved changes. */
export async function refreshFromDisk(): Promise<void> {
  for (const d of useStore.getState().docs) {
    if (!d.snapshot.file || d.snapshot.modified || d.sim) continue
    const s = await core<Snapshot | null>('doc.refresh', { docId: d.id })
    if (s) applySnapshot(s, EMPTY_SEL)
  }
}
