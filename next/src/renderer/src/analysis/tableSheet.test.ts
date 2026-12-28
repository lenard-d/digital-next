import { expect, it, vi } from 'vitest'
import { core, dn } from '../api'
import { saveTable, startTableSession } from './tableSheet'

vi.mock('../api', () => ({ core: vi.fn(async () => null), dn: { saveDialog: vi.fn() } }))

it('saves the table that is open when the file dialog closes', async () => {
  startTableSession(1)
  vi.mocked(dn.saveDialog).mockImplementation(async () => {
    startTableSession(2) // auto save made a new version of the circuit
    return '/tmp/a.tru'
  })
  expect(await saveTable()).toBe(true)
  expect(core).toHaveBeenCalledWith('table.save', { tableId: 2, path: '/tmp/a.tru' })
})
