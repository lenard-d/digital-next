import { beforeEach, expect, it, vi } from 'vitest'
import { copySelection, edit, nudgeSelection } from './actions'
import { core } from './api'
import type { Snapshot } from './protocol'
import { activeDoc, useStore, type Selection } from './store'

vi.mock('./api', () => ({ core: vi.fn(), dn: { writeClipboard: vi.fn() } }))

const part = (): Snapshot['elements'][number] => ({ k: 'k', name: 'And', x: 0, y: 0, box: [0, 0, 9, 9], pins: [] }) as unknown as Snapshot['elements'][number]
const circuit = (version: number): Snapshot =>
  ({ docId: 1, version, file: null, modified: false, elements: [part(), part()], wires: [] }) as unknown as Snapshot
const A: Selection = { elements: [0], wires: [] }
const B: Selection = { elements: [1], wires: [] }

const select = (selection: Selection): void => useStore.getState().setDoc(1, () => ({ selection }))

/** The core answers the next request only when the returned function is called. */
function holdAnswer(answer: Snapshot): () => void {
  let finish = (): void => {}
  vi.mocked(core).mockReturnValueOnce(new Promise((resolve) => { finish = () => resolve(answer) }))
  return () => finish()
}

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
  vi.mocked(core).mockResolvedValueOnce({ text: 'part' }).mockResolvedValue(circuit(3))
  const cut = copySelection(true)
  answer()
  await Promise.all([text, cut])
  expect(core).toHaveBeenLastCalledWith('doc.delete', { docId: 1, version: 2, elements: [1], wires: [] })
})
