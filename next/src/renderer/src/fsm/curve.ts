import type { FsmState } from '../protocol'

export type P = { x: number; y: number }

/**
 * Bézier points of the curve from state a to state b through the handle c, ending on the circles.
 * Three points for a transition between two states, four for a loop.
 */
export function transCurve(a: FsmState, b: FsmState, c: P): P[] {
  if (a === b || (a.x === b.x && a.y === b.y)) {
    // loop: leave and enter the state on both sides of the control point
    const ang = Math.atan2(c.y - a.y, c.x - a.x)
    const p0 = { x: a.x + a.r * Math.cos(ang - 0.45), y: a.y + a.r * Math.sin(ang - 0.45) }
    const p1 = { x: a.x + a.r * Math.cos(ang + 0.45), y: a.y + a.r * Math.sin(ang + 0.45) }
    const k = 1.35
    return [p0, { x: c.x + (p0.x - a.x) * k, y: c.y + (p0.y - a.y) * k }, { x: c.x + (p1.x - a.x) * k, y: c.y + (p1.y - a.y) * k }, p1]
  }
  const start = toward(a, c)
  const end = toward(b, c)
  // quadratic control point so the curve passes through c
  return [start, { x: 2 * c.x - (start.x + end.x) / 2, y: 2 * c.y - (start.y + end.y) / 2 }, end]
}

/** SVG path data of a curve. */
export function curvePath([start, ...rest]: P[]): string {
  return `M${start.x},${start.y} ${rest.length === 2 ? 'Q' : 'C'}${rest.map((p) => `${p.x},${p.y}`).join(' ')}`
}

/** Point of a curve at t between 0 and 1 (de Casteljau). */
export function curvePoint(points: P[], t: number): P {
  let p = points
  while (p.length > 1) p = p.slice(1).map((q, i) => ({ x: p[i].x + (q.x - p[i].x) * t, y: p[i].y + (q.y - p[i].y) * t }))
  return p[0]
}

function toward(s: FsmState, c: P): P {
  const dx = c.x - s.x
  const dy = c.y - s.y
  const l = Math.hypot(dx, dy) || 1
  return { x: s.x + (dx / l) * s.r, y: s.y + (dy / l) * s.r }
}
