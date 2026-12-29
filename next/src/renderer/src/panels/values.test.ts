import { expect, test } from 'vitest'
import { appendValues, clearValues, resetValues, selectSample, useValuesStore } from './values'

const signals = { names: ['Q'], bits: [1] }
const current = () => useValuesStore.getState().byDoc[1]

test('a selected sample stays paired with its drawing as the diagram scrolls', () => {
  resetValues(1, signals, 2, null)
  appendValues(1, Array.from({ length: 1999 }, () => ['0']))
  const image = { svg: '<g/>', registers: [] }
  appendValues(1, [['1']], [image])
  selectSample(1, 1999)
  appendValues(1, [['0'], ['1']], ['clock', 'fast'])
  expect(current().selected).toBe(1997)
  expect(current().drawings[1997]).toBe(image)
  expect(current().rows[1997]).toEqual(['1'])
  appendValues(1, Array.from({ length: 128 }, () => ['0']))
  expect(current().drawings[1869]).toBe('expired')
  expect(current().rows[1869]).toEqual(['1'])
  resetValues(1, signals, 3, null)
  expect(current().selected).toBeNull()
  expect(current().drawings).toEqual([])
  clearValues(1)
  expect(current()).toBeUndefined()
})
