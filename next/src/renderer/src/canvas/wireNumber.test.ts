import { expect, test } from 'vitest'
import { wireNumber } from './wireNumber'

test('64-bit readings do not pass through a JavaScript number', () => {
  const value = '18446744073709551614'
  expect(wireNumber({ name: 'data', value, bits: 64, floating: '0' })).toEqual({
    hex: '0xFFFFFFFFFFFFFFFE', decimal: value, signed: '-2', binary: '1'.repeat(63) + '0',
  })
})

test('only the high-impedance bits become Z', () => {
  expect(wireNumber({ name: '', value: '9', bits: 5, floating: '18' })).toEqual({ binary: 'Z10Z1' })
})
