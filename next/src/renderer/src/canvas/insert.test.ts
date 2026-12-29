import { beforeEach, expect, it, vi } from 'vitest'
import { core } from '../api'
import { activeDoc, useStore, type Selection } from '../store'
import type { Snapshot } from '../protocol'
import { place, useInsert, type Floating } from './insert'

vi.mock('../api', () => ({ core: vi.fn(), dn: {} }))

const circuit = (version: number, parts: number): Snapshot =>
  ({ docId: 1, version, numbering: 0, file: null, modified: true, elements: Array.from({ length: parts }, () => ({ k: 'k' })), wires: [] }) as unknown as Snapshot
const and = { kind: 'element', name: 'And', rot: 0, dragging: false } as unknown as Floating
const or = { ...and, name: 'Or' } as Floating
const paste = { kind: 'paste', text: 'part', elements: [], wires: [] } as Floating

const select = (selection: Selection): void => useStore.getState().setDoc(1, () => ({ selection }))
const float = (f: Floating | null): void => useInsert.getState().set(f)
const floating = (): Floating | null => useInsert.getState().floating

/** The core answers the next request only when the returned function is called. */
function holdAnswer(answer: Snapshot): () => void {
  let finish = (): void => {}
  vi.mocked(core).mockReturnValueOnce(new Promise((resolve) => { finish = () => resolve(answer) }))
  return () => finish()
}

beforeEach(() => {
  vi.resetAllMocks()
  useStore.setState(useStore.getInitialState())
  useStore.getState().addDoc(circuit(1, 2))
  float(null)
})

it.each([and, paste])('selects the placed parts, but keeps a newer selection ($kind)', async (item) => {
  float(item)
  let answer = holdAnswer(circuit(2, 3))
  let placing = place({ x: 0, y: 0 }, false)
  answer()
  await placing
  expect(activeDoc()?.selection.elements).toEqual([2])
  expect(floating()).toBeNull()

  float(item)
  answer = holdAnswer(circuit(3, 4))
  placing = place({ x: 0, y: 0 }, false)
  select({ elements: [1], wires: [] })
  answer()
  await placing
  expect(activeDoc()?.selection.elements).toEqual([1])
})

it('selects only the pasted parts if an earlier insert is answered during the paste', async () => {
  float(and)
  const first = holdAnswer(circuit(2, 3))
  const second = holdAnswer(circuit(3, 5))
  const placing = [place({ x: 0, y: 0 }, true)]
  float(paste)
  placing.push(place({ x: 0, y: 0 }, false))
  first()
  second()
  await Promise.all(placing)
  expect(activeDoc()?.selection.elements).toEqual([3, 4])
})

it.each([
  { name: 'a newer part', keep: false, next: or },
  { name: 'a newer part after a copy', keep: true, next: or },
  { name: 'Escape', keep: true, next: null },
])('a late answer does not undo $name', async ({ keep, next }) => {
  float(and)
  const answer = holdAnswer(circuit(2, 3))
  const placing = place({ x: 0, y: 0 }, keep)
  float(next)
  answer()
  await placing
  expect(floating()).toBe(next)
})
