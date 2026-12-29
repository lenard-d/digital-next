import type { ElementInfo, WireInfo } from '../protocol'

type Part = Pick<ElementInfo, 'x' | 'y' | 'name'> & { values: Record<string, unknown> }
type Wire = Pick<WireInfo, 'x1' | 'y1' | 'x2' | 'y2'>
type Circuit = { elements: Part[]; wires: Wire[] }
type Item = { type: 'wire' | 'part'; name: string; x: number; y: number; x2: number; y2: number; pos: string; shape: string; values: Record<string, string>; index: number }
export type Difference = {
  kind: 'diffAdded' | 'diffRemoved' | 'diffChanged' | 'diffMoved'
  before?: Item
  after?: Item
  details: Detail[]
}
/** One changed attribute, or the position if there is no key. */
export type Detail = { key?: string; before?: string; after?: string }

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
    return { type: 'part', name, x, y, x2: x, y2: y, pos: `${x},${y}`, values: attrs, shape: JSON.stringify(attrs), index }
  })
  const wires = circuit.wires.map(({ x1, y1, x2, y2 }, index): Item => {
    if (x1 > x2 || (x1 === x2 && y1 > y2)) {
      ;[x1, x2] = [x2, x1]
      ;[y1, y2] = [y2, y1]
    }
    return { type: 'wire', name: '', x: x1, y: y1, x2, y2, pos: `${x1},${y1} → ${x2},${y2}`, shape: `${x2 - x1},${y2 - y1}`, values: {}, index }
  })
  return [...parts, ...wires].sort((a, b) => a.x - b.x || a.y - b.y || a.shape.localeCompare(b.shape) || a.name.localeCompare(b.name))
}

function difference(before: Item, after: Item): Difference | null {
  const details: Detail[] = []
  for (const key of new Set([...Object.keys(before.values), ...Object.keys(after.values)])) {
    const a = before.values[key], b = after.values[key]
    if (a !== b) details.push({ key, before: a, after: b })
  }
  const changed = details.length > 0 || before.shape !== after.shape
  if (before.pos !== after.pos) details.push({ before: before.pos, after: after.pos })
  return details.length ? { kind: changed ? 'diffChanged' : 'diffMoved', before, after, details } : null
}

type Shift = [dx: number, dy: number]
/** For circuits with thousands of equal parts, this many of each kind are enough to find the shift. */
const SAMPLE = 60

/**
 * The shift that puts the most equal parts on each other. If the user moves everything to make room
 * and then edits, the parts are still paired by their place. No shift if two shifts are equally good.
 */
function commonShift(left: Item[], right: Item[]): Shift {
  const groups = new Map<string, Item[]>()
  const kind = (item: Item): string => JSON.stringify([item.type, item.name, item.shape])
  for (const item of right) {
    const group = groups.get(kind(item))
    if (group) group.push(item)
    else groups.set(kind(item), [item])
  }
  const used = new Map<string, number>()
  const votes = new Map<string, { shift: Shift; count: number }>()
  for (const a of left) {
    const n = used.get(kind(a)) ?? 0
    if (n >= SAMPLE) continue
    used.set(kind(a), n + 1)
    for (const b of groups.get(kind(a)) ?? []) {
      const shift: Shift = [b.x - a.x, b.y - a.y]
      const vote = votes.get(shift.join())
      if (vote) vote.count++
      else votes.set(shift.join(), { shift, count: 1 })
    }
  }
  let best = { shift: [0, 0] as Shift, count: 0 }
  for (const vote of votes.values()) {
    if (vote.count > best.count) best = vote
    else if (vote.count === best.count) best = { shift: [0, 0], count: best.count }
  }
  return best.shift
}

/** Pair each group in coordinate order on both sides. Reversing the inputs gives the inverse pairs. */
export function compare(before: Circuit, after: Circuit): Difference[] {
  const a = items(before), b = items(after)
  const left = new Set(a), right = new Set(b)
  const changes: Difference[] = []
  function match(key: (item: Item, shift: Shift) => string | undefined, shift: Shift = [0, 0]): void {
    const groups = new Map<string, Item[]>()
    function identity(item: Item, by: Shift): string | undefined {
      const field = key(item, by)
      return field === undefined ? undefined : JSON.stringify([item.type, item.name, field])
    }
    for (const item of right) {
      const id = identity(item, [0, 0])
      if (id === undefined) continue
      const group = groups.get(id)
      if (group) group.push(item)
      else groups.set(id, [item])
    }
    for (const group of groups.values()) group.reverse()
    for (const a of left) {
      const id = identity(a, shift)
      if (id === undefined) continue
      const b = groups.get(id)?.pop()
      if (!b) continue
      left.delete(a)
      right.delete(b)
      const change = difference(a, b)
      if (change) changes.push(change)
    }
  }
  const at = (x: number, y: number, [dx, dy]: Shift): string => `${x + dx},${y + dy}`
  const parts = a.filter((item) => item.type === 'part')
  const shift = commonShift(parts.length && after.elements.length ? parts : a, b)
  // The second pass finds the parts that stayed when the user moved only a group.
  for (const by of [shift, [0, 0] as Shift]) match((item, d) => JSON.stringify([at(item.x, item.y, d), item.shape]), by)
  match((item) => item.values.Label || undefined)
  // A part with a new value at its old place, before equal parts anywhere else.
  match((item) => item.shape)
  match((item, d) => (item.type === 'part' ? at(item.x, item.y, d) : undefined), shift)
  match((item, d) => (item.type === 'wire' ? at(item.x, item.y, d) : undefined), shift)
  match((item, d) => (item.type === 'wire' ? at(item.x2, item.y2, d) : undefined), shift)
  for (const item of left) changes.push({ kind: 'diffRemoved', before: item, details: [{ before: item.pos }] })
  for (const item of right) changes.push({ kind: 'diffAdded', after: item, details: [{ after: item.pos }] })
  return changes
}
