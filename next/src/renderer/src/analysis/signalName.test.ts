import { expect, it } from 'vitest'
import { signalName } from './signalName'

it('writes state signals as on paper', () => {
  expect(signalName('Z_1^{n+1}')).toBe('Z₁ⁿ⁺¹')
  expect(signalName('Z_0^n')).toBe('Z₀ⁿ')
  expect(signalName('Z_10^n')).toBe('Z₁₀ⁿ')
  expect(signalName('A_{12}')).toBe('A₁₂')
})

it('leaves every other name as it is', () => {
  for (const name of ['A', 'Reset', 'C_i', 'C_i-1', 'A_', '_1', 'A^B', 'Z_1^{x}', 'A_1_2', '']) expect(signalName(name)).toBe(name)
})
