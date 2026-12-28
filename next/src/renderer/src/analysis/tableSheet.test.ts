import { expect, it, vi } from 'vitest'
import { core, dn } from '../api'
import { saveTable, startTableSession, type Table } from './tableSheet'

vi.mock('../api', () => ({ core: vi.fn(async () => null), dn: { saveDialog: vi.fn() } }))

const table = (tableId: number): Table => ({ tableId, inputs: [], outputs: [], rows: [], rowsTotal: 0, expressions: [], kmaps: [] })

it('saves the table that is open when the file dialog closes', async () => {
  startTableSession(table(1))
  vi.mocked(dn.saveDialog).mockImplementation(async () => {
    startTableSession(table(2)) // auto save made a new version of the circuit
    return '/tmp/a.tru'
  })
  expect(await saveTable()).toBe(true)
  expect(core).toHaveBeenCalledWith('table.save', { tableId: 2, path: '/tmp/a.tru' })
})
