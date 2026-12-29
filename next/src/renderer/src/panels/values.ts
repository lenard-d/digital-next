import { create } from 'zustand'
import type { Box, Drawing } from '../protocol'

type Signals = { names: string[]; bits: number[] }
export type Recording = Signals & {
  /** The circuit that was measured. A save does not change its revision. */
  revision: number
  box: Box | null
  rows: string[][]
  drawings: Drawing[]
  selected: number | null
  offset: number
}

type ValuesStore = { byDoc: Record<number, Recording> }

const MAX_ROWS = 2000
const MAX_DRAWING_CHARS = 4 * 1024 * 1024
const MAX_DRAWINGS = 128

export const useValuesStore = create<ValuesStore>(() => ({ byDoc: {} }))

export function useValues(docId: number): Recording | undefined {
  return useValuesStore((s) => s.byDoc[docId])
}

function save(docId: number, recording: Recording): void {
  useValuesStore.setState((s) => ({ byDoc: { ...s.byDoc, [docId]: recording } }))
}

export function clearValues(docId: number): void {
  const byDoc = { ...useValuesStore.getState().byDoc }
  delete byDoc[docId]
  useValuesStore.setState({ byDoc })
}

export function resetValues(docId: number, signals: Signals, revision: number, box: Box | null): void {
  save(docId, { ...signals, revision, box, rows: [], drawings: [], selected: null, offset: 0 })
}

/** True while the drawing of a past step covers the circuit. */
export function isPastShown(doc: { id: number; snapshot: { revision: number } }): boolean {
  const r = useValuesStore.getState().byDoc[doc.id]
  return !!r && r.selected !== null && r.revision === doc.snapshot.revision
}

export function selectSample(docId: number, index: number | null): void {
  const r = useValuesStore.getState().byDoc[docId]
  if (r && (index === null || r.rows[index])) save(docId, { ...r, selected: index })
}

export function appendValues(docId: number, rows: string[][], images: Drawing[] = []): void {
  const r = useValuesStore.getState().byDoc[docId]
  if (!r || !rows.length) return
  const dropped = Math.max(0, r.rows.length + rows.length - MAX_ROWS)
  const drawings = [...r.drawings, ...rows.map((_, i) => images[i] ?? 'expired')].slice(-MAX_ROWS)
  let budget = MAX_DRAWING_CHARS
  for (let i = drawings.length - 1; i >= 0; i--) {
    const drawing = drawings[i]
    if (typeof drawing === 'string') continue
    budget -= drawing.svg.length
    if (budget < 0 || drawings.length - i > MAX_DRAWINGS) drawings[i] = 'expired'
  }
  const selected = r.selected === null || r.selected < dropped ? null : r.selected - dropped
  save(docId, { ...r, drawings, selected, offset: r.offset + dropped, rows: [...r.rows, ...rows].slice(-MAX_ROWS) })
}
