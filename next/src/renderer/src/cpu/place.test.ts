import { describe, expect, it, vi } from 'vitest'
import type { CpuDifference, CpuPlace } from '../protocol'
import { t } from '../../../shared/i18n'

vi.mock('../api', () => ({ core: vi.fn(), dn: {} }))
const { where } = await import('./CpuPanel')

const jump = { kind: 'pc', place: 0, expected: 0x18, actual: 0x14, halfCycles: 18, missing: false, pipeline: false } as CpuDifference
const place: CpuPlace = { elements: [3], labels: [], type: 'Register', same: 22 }

describe('where', () => {
  it('does not say that the program counter of a pipeline was compared, or that it shows the value at this clock change', () => {
    expect(where(jump, place)).toContain(t('cpuPlaceSame', 22))
    expect(where({ ...jump, pipeline: true }, place)).toBe(t('cpuPlaceJump', t('cpuPlaceNoLabel', 'Register'), '0x18', '0x14', 19))
  })
})
