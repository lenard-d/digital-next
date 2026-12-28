import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { copySelection, deleteSelection, edit, nudgeSelection, revertToOpened } from './actions'
import { core, dn } from './api'
import { runCommand } from './commands'
import type { Snapshot } from './protocol'
import { activeDoc, useStore, type Selection } from './store'

vi.mock('./api', () => ({ core: vi.fn(), dn: { writeClipboard: vi.fn() } }))

const part = (): Snapshot['elements'][number] => ({ k: 'k', name: 'And', x: 0, y: 0, box: [0, 0, 9, 9], pins: [] }) as unknown as Snapshot['elements'][number]
const circuit = (version: number, numbering = 0): Snapshot =>
  ({ docId: 1, version, numbering, file: null, modified: false, elements: [part(), part()], wires: [] }) as unknown as Snapshot
const A: Selection = { elements: [0], wires: [] }
const B: Selection = { elements: [1], wires: [] }

const select = (selection: Selection): void => useStore.getState().setDoc(1, () => ({ selection }))

/** The core answers the next request only when the returned function is called. */
function holdAnswer(answer: Snapshot): () => void {
  let finish = (): void => {}
  vi.mocked(core).mockReturnValueOnce(new Promise((resolve) => { finish = () => resolve(answer) }))
  return () => finish()
}

afterEach(() => void vi.useRealTimers())
beforeEach(() => {
  vi.resetAllMocks()
  useStore.setState(useStore.getInitialState())
  useStore.getState().addDoc(circuit(1))
  select(A)
})

it('keeps the part that the user selects while an edit is on its way', async () => {
  const answer = holdAnswer(circuit(2))
  const move = nudgeSelection(20, 0)
  select(B)
  answer()
  await move
  expect(activeDoc()?.selection).toEqual(B)
})

it('cuts the selected part when an earlier edit is answered late', async () => {
  const answer = holdAnswer(circuit(2))
  const text = edit('doc.setAttrs', { element: 0, values: { Label: 'New' } })
  select(B)
  vi.mocked(core).mockResolvedValueOnce({ text: 'part', version: 2 }).mockResolvedValue(circuit(3))
  const cut = copySelection(true)
  answer()
  await Promise.all([text, cut])
  expect(core).toHaveBeenLastCalledWith('doc.delete', { docId: 1, version: 1, copied: 2, elements: [1], wires: [] })
})

it('selects nothing after a revert, because the numbers of the parts are new', async () => {
  useStore.getState().setDoc(1, (d) => ({ snapshot: { ...d.snapshot, canRevert: true } }))
  const answer = holdAnswer(circuit(2, 2))
  const revert = revertToOpened()
  select(B)
  answer()
  await revert
  expect(activeDoc()?.selection).toEqual({ elements: [], wires: [] })
})

it('sends each action with the version that its part numbers belong to', async () => {
  const answer = holdAnswer(circuit(2, 2))
  const first = deleteSelection()
  select(B)
  vi.mocked(core).mockResolvedValue({ outdated: true })
  const refused = nudgeSelection(20, 0)
  expect(core).toHaveBeenLastCalledWith('doc.move', expect.objectContaining({ version: 1, elements: [1] }))
  answer()
  await Promise.all([first, refused])
  expect(activeDoc()?.snapshot.version).toBe(2)
  expect(useStore.getState().toasts).toHaveLength(1)
})

it.each([
  { change: 'the circuit is loaded again', act: () => useStore.getState().setDoc(1, () => ({ snapshot: circuit(2, 2) })) },
  { change: 'another tab is opened', act: () => useStore.getState().addDoc({ ...circuit(5), docId: 2 }) },
])('adds a prefix to the parts that were selected before $change', async ({ act }) => {
  select(B)
  runCommand('addPrefix')
  act()
  vi.mocked(core).mockResolvedValue({ outdated: true })
  useStore.getState().prompt?.onSubmit('X')
  expect(core).toHaveBeenLastCalledWith('edit.prefix', { docId: 1, version: 1, prefix: 'X', add: true, elements: [1] })
})

it('Cut gives up when the core is busy, and a late answer deletes nothing', async () => {
  vi.useFakeTimers()
  let late = (_: { text: string }): void => {}
  vi.mocked(core).mockReturnValueOnce(new Promise((resolve) => { late = resolve }))
  const cut = copySelection(true)
  await vi.advanceTimersByTimeAsync(5000)
  await cut
  late({ text: 'part' })
  await vi.runAllTimersAsync()
  expect(core).toHaveBeenCalledTimes(1)
  expect(dn.writeClipboard).not.toHaveBeenCalled()
})

it('keeps the same wires selected when an edit reorders, joins or splits them', async () => {
  const wire = { x1: 0, y1: 0, x2: 20, y2: 0, k: 'w' }
  const wires = [wire, wire, wire, wire]
  select({ elements: [1], wires: [0, 1, 3] })
  vi.mocked(core).mockResolvedValue({ ...circuit(2), wires, wireMap: { 0: [2], 1: [0, 3], 3: [2] } })
  await nudgeSelection(0, 20)
  expect(activeDoc()?.selection).toEqual({ elements: [1], wires: [2, 0, 3] })
})

it('ignores a late extraction result after another edit has changed the circuit', async () => {
  const answer = holdAnswer(circuit(2, 2))
  const extraction = edit('doc.extract', { elements: [0], name: 'Vote' })
  useStore.getState().setDoc(1, () => ({ snapshot: circuit(3, 2), selection: B }))
  answer()
  await extraction
  expect(activeDoc()?.snapshot.version).toBe(3)
  expect(activeDoc()?.selection).toEqual(B)
})

it('uses the original file and parts when the subcircuit name arrives late', () => {
  useStore.getState().setDoc(1, () => ({ snapshot: { ...circuit(2), revision: 1, file: '/old.dig' } }))
  runCommand('extract')
  useStore.getState().setDoc(1, () => ({ snapshot: { ...circuit(3), revision: 2, file: '/new.dig' }, selection: B }))
  vi.mocked(core).mockResolvedValue({ outdated: true })
  useStore.getState().prompt?.onSubmit('Vote')
  expect(core).toHaveBeenCalledWith('doc.extract', {
    docId: 1, version: 2, label: expect.any(String), file: '/old.dig', name: 'Vote', ...A,
  })
})
