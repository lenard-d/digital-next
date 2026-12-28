import type { Snapshot } from './protocol'

/**
 * True if the document only got a save between two snapshots. A save also raises the version,
 * and auto save does it while the user works. After a save the parts and wires have the same numbers.
 */
export function onlySaved(before: Snapshot, now: Snapshot): boolean {
  if (before.version === now.version) return true
  return (
    !now.modified &&
    before.elements.length === now.elements.length &&
    before.wires.length === now.wires.length &&
    before.elements.every((e, i) => {
      const n = now.elements[i]
      return e.name === n.name && e.k === n.k && e.x === n.x && e.y === n.y && e.rot === n.rot
    }) &&
    before.wires.every((w, i) => {
      const n = now.wires[i]
      return w.x1 === n.x1 && w.y1 === n.y1 && w.x2 === n.x2 && w.y2 === n.y2
    })
  )
}
