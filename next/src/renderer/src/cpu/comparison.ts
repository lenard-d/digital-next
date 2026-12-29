import { edit, startSim } from '../actions'
import { core, dn } from '../api'
import { activeDoc, EMPTY_SEL, useStore, type DocState } from '../store'
import type { CpuDifference, CpuParts, CpuResult, CpuRole } from '../protocol'

/** One of the programs of the app, or a trace file of the user. */
export type CpuProgram = { program: string } | { path: string }

/** The comparison of the CPU in a tab. */
export type CpuCheck = {
  /** Null while the circuit has an error. */
  parts: CpuParts | null
  error?: string
  chosen: CpuProgram
  /** A trace file stays in the list after another program is chosen. */
  ownFile?: string
  result: (CpuResult & { of: CpuProgram }) | null
  running: boolean
}

function update(docId: number, change: Partial<CpuCheck>): void {
  useStore.getState().setDoc(docId, (d) => ({ cpu: { ...(d.cpu ?? EMPTY), ...change } }))
}

const EMPTY: CpuCheck = { parts: null, chosen: { program: 'arithmetic' }, result: null, running: false }

/** Opens the panel. The panel then asks for the parts. */
export function openCpuCheck(): void {
  const d = activeDoc()
  if (!d) return
  if (!d.cpu) update(d.id, {})
  useStore.setState({ panelOpen: true, panelTab: 'cpu' })
}

/**
 * Finds the parts of the CPU in the circuit as it is now. Not after each edit: this builds the whole circuit, and
 * parts in VHDL or Verilog start another program. Resolves to false if the circuit has an error.
 */
export async function findParts(docId: number): Promise<boolean> {
  try {
    update(docId, { parts: await core<CpuParts>('cpu.parts', { docId }), error: undefined })
    return true
  } catch (e) {
    update(docId, { parts: null, error: e instanceof Error ? e.message : String(e), result: null })
    return false
  }
}

export async function choosePart(d: DocState, role: CpuRole, part: string): Promise<void> {
  if (await edit('cpu.choose', { role, part }, undefined, d)) await findParts(d.id)
}

export const chooseProgram = (d: DocState, chosen: CpuProgram): void => update(d.id, { chosen })

export async function chooseTraceFile(d: DocState): Promise<void> {
  const [path] = (await dn.openDialog({ filters: [{ name: 'Trace', extensions: ['trace', 'txt'] }] })) as string[]
  if (path) update(d.id, { chosen: { path }, ownFile: path })
}

export async function compareCpu(d: DocState): Promise<void> {
  const of = d.cpu?.chosen ?? EMPTY.chosen
  update(d.id, { running: true })
  try {
    if (!(await findParts(d.id))) return
    update(d.id, { result: { ...(await core<CpuResult>('cpu.compare', { docId: d.id, ...of })), of } })
  } catch (e) {
    // A tab that was closed in the meantime needs no answer.
    if (useStore.getState().docs.some((open) => open.id === d.id)) throw e
  } finally {
    update(d.id, { running: false })
  }
}

/** Starts the simulation with the program and stops just before the difference. */
export async function showDifference(docId: number, { of, kind, place, expected, actual, parts, halfCycles }: CpuDifference & { of: CpuProgram }): Promise<void> {
  await startSim(false, { ...of, kind, place, expected, actual, parts, halfCycles })
  // Without a view, the canvas moves to the marked parts.
  useStore.getState().setDoc(docId, (d) => (d.sim?.marked.elements.length ? { view: null } : {}))
}

/** Removes the mark at the difference of a CPU. */
export const unmark = (docId: number): void =>
  useStore.getState().setDoc(docId, (d) => (d.sim?.marked.elements.length ? { sim: { ...d.sim, marked: EMPTY_SEL } } : {}))
