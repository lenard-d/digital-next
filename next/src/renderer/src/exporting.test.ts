import { afterEach, expect, it, vi } from 'vitest'
import { exportImage } from './exporting'
import { core, dn } from './api'
import { activeMachine } from './store'

vi.mock('./api', () => ({ core: vi.fn(), dn: { saveDialog: vi.fn() } }))
vi.mock('./store', () => ({ activeMachine: vi.fn(), toast: vi.fn() }))
vi.mock('./fsm/machines', () => ({ machineTitle: () => 'draft.fsm' }))

afterEach(() => { vi.unstubAllGlobals() })

it('exports the unsaved edit that finished while the dialog was open', async () => {
  vi.stubGlobal('document', { querySelector: () => null })
  const state = { name: 'Old', number: 0, values: '', initial: true, defaultDC: false, x: 0, y: 0, r: 70 }
  const fsm = { fsmId: 7, states: [state], transitions: [] }
  const draft = { ...fsm, file: null, modified: true, canUndo: true, canRedo: false, canRevert: false, numbering: 0, version: 1, fileHash: 0 }
  vi.mocked(activeMachine, { partial: true }).mockReturnValue({ id: -1, fsm: draft })
  vi.mocked(dn.saveDialog).mockResolvedValue('draft.svg')
  vi.mocked(core).mockResolvedValue({ ...fsm, states: [{ ...state, name: 'New' }] })
  await exportImage('svg')
  expect(core).toHaveBeenCalledWith('fsm.export', { path: 'draft.svg', svg: expect.stringContaining('>New</text>') })
})

it('does not open a dialog or write a file for an empty machine', async () => {
  vi.clearAllMocks()
  const fsm = { fsmId: 7, file: null, modified: false, canUndo: false, canRedo: false, canRevert: false, numbering: 0, version: 1, fileHash: 0, states: [], transitions: [] }
  vi.mocked(activeMachine, { partial: true }).mockReturnValue({ id: -1, fsm })
  await exportImage('svg')
  expect(dn.saveDialog).not.toHaveBeenCalled()
  expect(core).not.toHaveBeenCalled()
})
