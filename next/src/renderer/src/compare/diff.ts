import type { ElementInfo, WireInfo } from '../protocol'

type Part = Pick<ElementInfo, 'x' | 'y' | 'name'> & { values: Record<string, unknown> }
type Wire = Pick<WireInfo, 'x1' | 'y1' | 'x2' | 'y2'>
type Circuit = { elements: Part[]; wires: Wire[] }
type Item = { type: 'wire' | 'part'; name: string; x: number; y: number; pos: string; shape: string; values: Record<string, string>; index: number }
export type Difference = {
  kind: 'diffAdded' | 'diffRemoved' | 'diffChanged' | 'diffMoved'
  before?: Item
  after?: Item
  details: string[]
}

function canonical(value: unknown): string {
  if (typeof value === 'string') return value
  if (value && typeof value === 'object' && !Array.isArray(value)) {
    return JSON.stringify(value, Object.keys(value).sort())
  }
  return JSON.stringify(value)
}

function items(circuit: Circuit): Item[] {
  const parts = circuit.elements.map(({ x, y, name, values }, index): Item => {
    const attrs = Object.fromEntries(Object.keys(values).sort().map(key => [key, canonical(values[key])]))
    return { type: 'part', name, x, y, pos: `${x},${y}`, values: attrs, shape: JSON.stringify(attrs), index }
  })
  const wires = circuit.wires.map(({ x1, y1, x2, y2 }, index): Item => {
    if (x1 > x2 || (x1 === x2 && y1 > y2)) {
      ;[x1, x2] = [x2, x1]
      ;[y1, y2] = [y2, y1]
    }
    return { type: 'wire', name: '', x: x1, y: y1, pos: `${x1},${y1} → ${x2},${y2}`, shape: `${x2 - x1},${y2 - y1}`, values: {}, index }
  })
  return [...parts, ...wires].sort((a, b) => a.x - b.x || a.y - b.y || a.shape.localeCompare(b.shape) || a.name.localeCompare(b.name))
}

function difference(before: Item, after: Item): Difference | null {
  const details: string[] = []
  for (const key of new Set([...Object.keys(before.values), ...Object.keys(after.values)])) {
    const a = before.values[key], b = after.values[key]
    if (a !== b) details.push(`${key} · ${a ?? '∅'} → ${b ?? '∅'}`)
  }
  const changed = details.length > 0 || before.shape !== after.shape
  if (before.pos !== after.pos) details.push(`(${before.pos}) → (${after.pos})`)
  return details.length ? { kind: changed ? 'diffChanged' : 'diffMoved', before, after, details } : null
}

/** Pair each group in coordinate order on both sides. Reversing the inputs gives the inverse pairs. */
export function compare(before: Circuit, after: Circuit): Difference[] {
  const a = items(before), b = items(after)
  // Match a translation before exact positions. Adjacent copies can occupy each other's old locations.
  if (a.length && a.length === b.length) {
    const dx = b[0].x - a[0].x, dy = b[0].y - a[0].y
    if (a.every((item, i) => item.name === b[i].name && item.type === b[i].type && item.shape === b[i].shape &&
        item.x + dx === b[i].x && item.y + dy === b[i].y)) {
      return dx || dy ? a.flatMap((item, i) => difference(item, b[i]) ?? []) : []
    }
  }
  const left = new Set(a), right = new Set(b)
  const changes: Difference[] = []
  function match(key: (item: Item) => string | undefined): void {
    const groups = new Map<string, Item[]>()
    function identity(item: Item): string | undefined {
      const field = key(item)
      return field === undefined ? undefined : JSON.stringify([item.type, item.name, field])
    }
    for (const item of right) {
      const id = identity(item)
      if (id === undefined) continue
      const group = groups.get(id)
      if (group) group.push(item)
      else groups.set(id, [item])
    }
    for (const group of groups.values()) group.reverse()
    for (const a of left) {
      const id = identity(a)
      if (id === undefined) continue
      const b = groups.get(id)?.pop()
      if (!b) continue
      left.delete(a)
      right.delete(b)
      const change = difference(a, b)
      if (change) changes.push(change)
    }
  }
  match(item => JSON.stringify([item.pos, item.shape]))
  match(item => item.values.Label || undefined)
  match(item => item.shape)
  match(item => item.type === 'part' ? item.pos : undefined)
  for (const end of [0, 1]) match(item => item.type === 'wire' ? item.pos.split(' → ')[end] : undefined)
  for (const item of left) changes.push({ kind: 'diffRemoved', before: item, details: [item.pos] })
  for (const item of right) changes.push({ kind: 'diffAdded', after: item, details: [item.pos] })
  return changes
}
