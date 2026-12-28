import { beforeEach, expect, it, vi } from 'vitest'
import { numberPin } from './actions'
import { core } from './api'
import type { Snapshot } from './protocol'
import { useStore } from './store'

vi.mock('./api', () => ({ CoreError: class extends Error {}, core: vi.fn(), dn: {} }))

const circuit = { docId: 1, version: 1, numbering: 0, file: null, modified: true, elements: [{ k: 'k' }, { k: 'k' }], wires: [] } as unknown as Snapshot
const next = (): number | null => useStore.getState().pinWizard

beforeEach(() => {
  vi.resetAllMocks()
  useStore.setState(useStore.getInitialState())
  useStore.getState().addDoc(circuit)
  useStore.setState({ pinWizard: 1 })
})

it('gives two quick clicks different numbers', async () => {
  vi.mocked(core).mockResolvedValue(circuit)
  await Promise.all([numberPin(0), numberPin(1)])
  expect(vi.mocked(core).mock.calls.map(([, p]) => p?.pin)).toEqual(['1', '2'])
  expect(next()).toBe(3)
})

it.each([
  { name: 'refused', answer: () => vi.mocked(core).mockResolvedValueOnce({ outdated: true }) },
  { name: 'failed', answer: () => vi.mocked(core).mockRejectedValueOnce(new Error('no pin')) },
])('does not count a $name click', async ({ answer }) => {
  answer()
  await numberPin(0)
  expect(next()).toBe(1)
})

it.each([{ outdated: true }, circuit])('stays off if Escape comes before the answer', async (answer) => {
  vi.mocked(core).mockResolvedValueOnce(answer)
  const click = numberPin(0)
  useStore.setState({ pinWizard: null })
  await click
  expect(next()).toBeNull()
})
