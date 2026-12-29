import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { accepted, closeAll, closeDoc, edit } from './actions'
import { core, dn } from './api'
import { closeMachine, machineEdit } from './fsm/machines'
import { activeDoc, activeMachine, useStore } from './store'
import { TextDraft } from './textDraft'

vi.mock('./api', () => ({ CoreError: class extends Error {}, core: vi.fn(), dn: { unsavedDialog: vi.fn(), refusedTextDialog: vi.fn() } }))

const clean = { fileHash: 0, version: 0, numbering: 0, file: null, modified: false, canUndo: false, canRedo: false, canRevert: false }
let docId = 0

beforeEach(() => {
  vi.resetAllMocks()
  useStore.setState(useStore.getInitialState())
  vi.mocked(dn.unsavedDialog).mockResolvedValue('cancel')
  docId++
})
afterEach(() => void vi.useRealTimers())

const circuit = {
  open: () => useStore.getState().addDoc({ ...clean, docId, version: 0, revision: 0, locked: false, elements: [], wires: [], notes: [] }),
  insert: () => edit('doc.insertElement', { name: 'And' }),
  close: () => closeDoc(),
  modified: () => activeDoc()?.snapshot.modified,
}
const machine = {
  open: () =>
    useStore.getState().addMachine({
      id: -docId, view: { x: 0, y: 0, scale: 1 }, fsm: { ...clean, fsmId: docId, states: [], transitions: [] },
    }),
  insert: () => machineEdit(activeMachine()!, 'addState', {}),
  close: () => closeMachine(activeMachine()!),
  modified: () => activeMachine()?.fsm.modified,
}

/** The core answers the next edit only when the returned function is called. */
function delayEdit(): () => void {
  let finish = (): void => {}
  vi.mocked(core).mockReturnValueOnce(
    new Promise((resolve) => {
      finish = () => resolve({ ...clean, docId, fsmId: docId, modified: true, elements: [], wires: [], states: [], transitions: [] })
    }),
  )
  return finish
}

const closes = [
  { name: 'circuit tab', tab: circuit, close: circuit.close },
  { name: 'window with a circuit', tab: circuit, close: closeAll },
  { name: 'state machine tab', tab: machine, close: machine.close },
  { name: 'window with a state machine', tab: machine, close: closeAll },
]

it.each(closes)('close of a $name waits for the first edit and then asks', async ({ tab, close }) => {
  tab.open()
  const finish = delayEdit()
  const inserting = tab.insert()
  const closing = close()
  await tab.insert() // refused, because the tab is about to close
  expect(dn.unsavedDialog).not.toHaveBeenCalled()
  expect(core).toHaveBeenCalledTimes(1)

  finish()
  await Promise.all([inserting, closing])
  expect(dn.unsavedDialog).toHaveBeenCalledOnce()
  expect(tab.modified()).toBe(true)
  expect(core).toHaveBeenCalledTimes(1)

  // Cancel keeps the tab, and it takes edits again.
  delayEdit()()
  await tab.insert()
  expect(core).toHaveBeenCalledTimes(2)
})

it.each(closes)('close of a $name asks and can discard if the core never answers', async ({ tab, close }) => {
  vi.useFakeTimers()
  vi.mocked(core).mockReturnValue(new Promise(() => {}))
  vi.mocked(dn.unsavedDialog).mockResolvedValue('discard')
  tab.open()
  void tab.insert()
  const closing = close()
  await vi.advanceTimersByTimeAsync(5000)
  expect(dn.unsavedDialog).toHaveBeenCalledOnce()
  if (close === closeAll) expect(await closing).toBe(true)
  else expect(useStore.getState().tabOrder).toEqual([])
})

it('asks if auto save gets no answer during a close', async () => {
  vi.useFakeTimers()
  vi.mocked(core).mockReturnValue(new Promise(() => {}))
  circuit.open()
  useStore.getState().setDoc(docId, (d) => ({ snapshot: { ...d.snapshot, file: '/tmp/a.dig', modified: true } }))
  useStore.setState({ autoSave: true })
  const closing = closeAll()
  await vi.advanceTimersByTimeAsync(5000)
  expect(dn.unsavedDialog).toHaveBeenCalledOnce()
  expect(await closing).toBe(false)
})

it('closes a tab without a question if its only edit failed', async () => {
  circuit.open()
  vi.mocked(core).mockRejectedValueOnce(new Error('no such part'))
  const inserting = expect(circuit.insert()).rejects.toThrow('no such part')
  await circuit.close()
  await inserting
  expect(dn.unsavedDialog).not.toHaveBeenCalled()
  expect(useStore.getState().docs).toHaveLength(0)
})

it.each([false, true])('refused text in a field asks when the window closes; close without it: %s', async (closed) => {
  vi.mocked(dn.refusedTextDialog).mockResolvedValue(closed)
  circuit.open()
  const field = new TextDraft('A')
  field.onSend = () => accepted(edit('doc.setAttrs', {}))
  const unmount = field.mount()
  vi.mocked(core).mockRejectedValueOnce(new Error('not a number'))
  field.type('abc')
  expect(await closeAll()).toBe(closed)
  expect(dn.refusedTextDialog).toHaveBeenCalledOnce()
  expect(dn.unsavedDialog).not.toHaveBeenCalled()
  expect(field.text).toBe('abc')
  unmount()
})

it.each([
  { name: 'cancel', end: () => vi.mocked(dn.unsavedDialog).mockResolvedValue('cancel') },
  { name: 'an error', end: () => vi.mocked(dn.unsavedDialog).mockRejectedValue(new Error('no dialog')) },
])('a field takes no text while its tab closes, and takes it again after $name', async ({ end }) => {
  end()
  circuit.open()
  const field = new TextDraft('A')
  field.onSend = (text) => accepted(edit('doc.setAttrs', { text }))
  const unmount = field.mount()
  field.type('B')
  const finish = delayEdit()
  const closing = closeDoc().catch(() => {})
  field.type('BC')
  expect(field.text).toBe('B')
  finish()
  await closing

  delayEdit()()
  field.type('BC')
  expect(await field.send()).toBe(true)
  expect(core).toHaveBeenLastCalledWith('doc.setAttrs', expect.objectContaining({ text: 'BC' }))
  unmount()
})

it('a field of another tab takes text while a tab closes', async () => {
  circuit.open()
  const finish = delayEdit()
  void circuit.insert()
  const closing = closeDoc()
  docId++
  circuit.open()
  const field = new TextDraft('A')
  field.type('B')
  expect(field.text).toBe('B')
  finish()
  await closing
})

it('closing the window asks for a tab whose last edit is answered during an earlier question', async () => {
  vi.useFakeTimers()
  circuit.open()
  useStore.getState().setDoc(docId, (d) => ({ snapshot: { ...d.snapshot, modified: true } }))
  docId++
  circuit.open()
  const finish = delayEdit()
  void circuit.insert()
  vi.mocked(dn.unsavedDialog).mockImplementationOnce(async () => {
    finish()
    for (let i = 0; i < 10; i++) await null // the answer is shown before the user clicks
    return 'discard'
  })
  const closing = closeAll()
  await vi.advanceTimersByTimeAsync(5000)
  expect(await closing).toBe(false)
  expect(dn.unsavedDialog).toHaveBeenCalledTimes(2)
})
