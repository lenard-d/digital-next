import { expect, test } from 'vitest'
import { compare, type Difference } from './diff'

const part = (x: number, label = '', bits = 1) => ({ name: 'In', x, y: 0, values: { Label: label, Bits: bits } })
const wire = (x1: number, x2: number) => ({ x1, y1: 0, x2, y2: 0 })

test('shifting a row by one place moves every part and wire, even with overlap', () => {
  const row = (x: number) => ({ elements: [part(x), part(x + 20)], wires: [wire(x, x + 20), wire(x + 20, x + 40)] })
  expect(compare(row(-20), row(0)).map(d => d.kind)).toEqual(Array(4).fill('diffMoved'))
})

test('an edit and a move keep the same label and report the old and new values', () => {
  const diff = compare({ elements: [part(0, 'A')], wires: [] }, { elements: [part(40, 'A', 4)], wires: [] })
  expect(diff).toMatchObject([{ kind: 'diffChanged', details: [{ key: 'Bits', before: '1', after: '4' }, { before: '0,0', after: '40,0' }] }])
})

test('changed wire endpoints, reversed wire directions and deleted parts', () => {
  const diff = compare({ elements: [part(0)], wires: [wire(0, 40), wire(40, 100)] },
    { elements: [], wires: [wire(40, 0), wire(40, 200)] })
  expect(diff.map(d => d.kind)).toEqual(['diffChanged', 'diffRemoved'])
})

test.each([
  ['a deleted part', (row: ReturnType<typeof part>[]) => row.slice(1), 'diffRemoved'],
  ['an added part', (row: ReturnType<typeof part>[]) => [part(500), ...row], 'diffAdded'],
  ['a changed part', (row: ReturnType<typeof part>[]) => [part(row[0].x, '', 4), ...row.slice(1)], 'diffChanged'],
])('finds %s after everything was shifted', (_name, edit, kind) => {
  const row = (dx: number) => [0, 20, 60, 120].map(x => part(x + dx))
  const diff = compare({ elements: row(0), wires: [] }, { elements: edit(row(20)), wires: [] })
  const others = diff.filter(d => d.kind === 'diffMoved')
  expect(others.every(d => d.after!.x - d.before!.x === 20)).toBe(true)
  expect(diff.filter(d => d.kind !== 'diffMoved').map(d => d.kind)).toEqual([kind])
  expect(others).toHaveLength(kind === 'diffAdded' ? 4 : 3)
})

test('reordering is invisible and swapping the sides reverses every match', () => {
  let seed = 127
  const next = () => (seed = seed * 16807 % 2147483647) % 12
  const circuit = () => ({
    elements: Array.from({ length: next() }, () => part(next(), String(next()), next())),
    wires: Array.from({ length: next() }, () => wire(next(), next())),
  })
  const pairs = (changes: Difference[]) => changes.map(d => [d.before?.type, d.before?.index, d.after?.type, d.after?.index].join('/')).sort()
  for (let i = 0; i < 150; i++) {
    const a = circuit(), b = circuit()
    expect(compare(a, a)).toEqual([])
    expect(compare(a, { elements: [...a.elements].reverse(), wires: [...a.wires].reverse() })).toEqual([])
    expect(pairs(compare(a, b))).toEqual(pairs(compare(b, a).map(d => ({ ...d, before: d.after, after: d.before }))))
  }
})
