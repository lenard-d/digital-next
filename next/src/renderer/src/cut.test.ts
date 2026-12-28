import { beforeEach, expect, it, vi } from 'vitest'
import { copySelection } from './actions'
import { core, dn } from './api'
import { useStore } from './store'

vi.mock('./api', () => ({ core: vi.fn(), dn: { writeClipboard: vi.fn() } }))

const source = {
  docId: 1, version: 1, revision: 1, file: null, fileHash: 0, modified: false, locked: false,
  canUndo: false, canRedo: false, canRevert: false, elements: [], wires: [], notes: [],
}

beforeEach(() => {
  vi.clearAllMocks()
  useStore.setState(useStore.getInitialState())
  const { addDoc, setDoc } = useStore.getState()
  addDoc({ numbering: 0, ...source, docId: 2 })
  addDoc({ numbering: 0, ...source })
  setDoc(1, () => ({ selection: { elements: [0], wires: [] } }))
  setDoc(2, () => ({ selection: { elements: [1], wires: [] } }))
  vi.mocked(core).mockResolvedValueOnce({ text: 'part', version: 3 }).mockResolvedValue(source)
})

async function startCut() {
  let finish = () => {}
  vi.mocked(dn.writeClipboard).mockReturnValueOnce(new Promise<void>((resolve) => { finish = resolve }))
  const cut = copySelection(true)
  await vi.waitFor(() => expect(dn.writeClipboard).toHaveBeenCalledWith('part'))
  return async () => {
    finish()
    await cut
  }
}

it('cuts only the copied selection even after changing selection and tab', async () => {
  const finish = await startCut()
  useStore.getState().setDoc(1, () => ({ selection: { elements: [2], wires: [] } }))
  useStore.setState({ activeId: 2 })
  await finish()
  expect(core).toHaveBeenCalledWith('doc.delete', expect.objectContaining({ docId: 1, elements: [0], wires: [] }))
  expect(core).toHaveBeenCalledTimes(2)
})

it('deletes only if nothing changed since the copy, so the core can refuse it', async () => {
  const finish = await startCut()
  useStore.getState().setDoc(1, () => ({ snapshot: { numbering: 0, ...source, version: 2 } }))
  await finish()
  expect(core).toHaveBeenLastCalledWith('doc.delete', expect.objectContaining({ version: 1, elements: [0], copied: 3 }))
})

it('cancels deletion if the source was closed', async () => {
  const finish = await startCut()
  useStore.getState().removeDoc(1)
  await finish()
  expect(core).toHaveBeenCalledTimes(1)
})

it('keeps the selection if the clipboard write fails', async () => {
  vi.mocked(dn.writeClipboard).mockRejectedValueOnce(new Error('clipboard unavailable'))
  await expect(copySelection(true)).rejects.toThrow('clipboard unavailable')
  expect(core).toHaveBeenCalledTimes(1)
})
