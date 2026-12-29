import type { Fsm, FsmState } from '../protocol'
import { curvePath, curvePoint, transCurve, type P } from './curve'

/**
 * State diagram as an SVG file for paper: black on white in both themes, with the positions
 * and curves of the editor. The file needs no style sheet and no font of the app.
 */

const SANS = "Helvetica, Arial, 'Liberation Sans', sans-serif"
const MONO = "Menlo, Consolas, 'DejaVu Sans Mono', monospace"
const LABEL_SIZE = 14
const LINE = 17
/** Longest line of a condition or an output list, in characters. */
const LABEL_CHARS = 28
const MARGIN = 20

export type Box = { x0: number; y0: number; x1: number; y1: number }
type Label = { x: number; lines: string[]; box: Box }

/** Estimated text width. Wide characters, such as Chinese ones, count as a full em. */
const textWidth = (s: string, size: number): number => [...s].reduce((w, c) => w + (c > '\u2e80' ? 1 : 0.61), 0) * size

/** Text for XML 1.0. Characters that XML does not allow are left out. */
const escapeXml = (s: string): string =>
  s
    .replace(/[^\t\n\r\u0020-\ud7ff\ue000-\ufffd\u{10000}-\u{10ffff}]/gu, '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')

/** Breaks a text at spaces into lines of at most max characters. A longer word keeps its own line. */
export function wrap(text: string, max: number): string[] {
  const lines: string[] = []
  for (const word of text.trim().split(/\s+/)) {
    const last = lines.at(-1)
    if (last !== undefined && last.length + 1 + word.length <= max) lines[lines.length - 1] = `${last} ${word}`
    else lines.push(word)
  }
  return lines
}

/** Estimated width of a bold name in Helvetica or Arial; capitals are wider than small letters. */
const nameWidth = (s: string, size: number): number =>
  [...s].reduce((w, c) => w + (c > '\u2e80' ? 1 : /[MWmw@%]/.test(c) ? 0.92 : /[\p{Lu}&]/u.test(c) ? 0.74 : /[iljI.,:;!|' ()[\]]/.test(c) ? 0.34 : 0.6), 0) * size

/** Smallest font size of a name that is still easy to read on paper. */
const MIN_NAME = 11
/** Height of the number below the name. */
const NUMBER = 16

/** Fills lines of the given widths with the text. Returns the lines and the text that is left over. */
function fill(text: string, widths: number[], size: number, breakWords: boolean): { lines: string[]; rest: string } {
  const lines: string[] = []
  let rest = text
  for (const width of widths) {
    if (!rest) break
    const chars = [...rest]
    let end = chars.length
    while (end > 0 && nameWidth(chars.slice(0, end).join(''), size) > width) end--
    if (end < chars.length) {
      const space = chars.lastIndexOf(' ', end)
      if (space > 0) end = space
      else if (!breakWords) break
    }
    lines.push(chars.slice(0, end).join(''))
    rest = chars.slice(end).join('').trimStart()
  }
  return { lines, rest }
}

/**
 * Name of a state in lines and a font size that fit into its circle together with the number.
 * Order: a smaller font, then a break inside a long word, then a cut with "…".
 */
export function fitName(s: Pick<FsmState, 'name' | 'r'>): { lines: string[]; size: number; cut: boolean } {
  const name = s.name.trim().replace(/\s+/g, ' ')
  const r = s.r - 5
  // widths of the circle at each of count lines
  const widths = (count: number, size: number): number[] => {
    const top = -(count * size * 1.2 + NUMBER) / 2
    return Array.from({ length: count }, (_, i) => {
      const y = Math.max(Math.abs(top + size * 1.2 * i), Math.abs(top + size * 1.2 * (i + 1)))
      return 2 * Math.sqrt(Math.max(0, r * r - y * y))
    })
  }
  const most = (size: number): number => Math.max(1, Math.floor((s.r * 1.5 - NUMBER) / (size * 1.2)))
  for (const breakWords of [false, true])
    for (let size = breakWords ? MIN_NAME : 17; size >= MIN_NAME; size--)
      for (let count = 1; count <= most(size); count++) {
        const { lines, rest } = fill(name, widths(count, size), size, breakWords)
        if (!rest) return { lines, size, cut: false }
      }
  const room = widths(most(MIN_NAME), MIN_NAME)
  const { lines } = fill(name, room, MIN_NAME, true)
  const last = [...(lines.pop() ?? '')]
  while (last.length && nameWidth(last.join('') + '…', MIN_NAME) > room[lines.length]) last.pop()
  return { lines: [...lines, last.join('').trimEnd() + '…'], size: MIN_NAME, cut: true }
}

const overlap = (a: Box, b: Box): boolean => a.x0 < b.x1 && b.x0 < a.x1 && a.y0 < b.y1 && b.y0 < a.y1

function onState(b: Box, s: FsmState): boolean {
  const x = Math.max(b.x0, Math.min(s.x, b.x1))
  const y = Math.max(b.y0, Math.min(s.y, b.y1))
  return Math.hypot(x - s.x, y - s.y) < s.r + 2
}

/** Label with its last baseline at y. */
function label(x: number, y: number, lines: string[]): Label {
  const w = Math.max(...lines.map((l) => textWidth(l, LABEL_SIZE))) / 2 + 3
  return { x, lines, box: { x0: x - w, y0: y - LINE * (lines.length - 1) - LABEL_SIZE, x1: x + w, y1: y + 4 } }
}

/** Ends of the arrow that marks an initial state, as in the editor. */
const startArrow = (s: FsmState): [P, P] => [
  { x: s.x - s.r * 2, y: s.y - s.r * 1.4 },
  { x: s.x - s.r * 0.814, y: s.y - s.r * 0.581 },
]

const samples = (curve: P[], count: number): P[] => Array.from({ length: count + 1 }, (_, i) => curvePoint(curve, i / count))

/**
 * Labels at the states (outputs) and at the transitions (condition and outputs).
 * A label moves to the nearest place where it covers no state, no other label and,
 * if possible, no arrow of another transition.
 */
export function placeLabels(fsm: Pick<Fsm, 'states' | 'transitions'>): Label[] {
  const { states, transitions } = fsm
  const curves = transitions.map((tr) => samples(transCurve(states[tr.from], states[tr.to], tr), 80))
  const starts = states.filter((s) => s.initial).flatMap((s) => samples(startArrow(s), 20))
  const placed: Label[] = []

  const place = (candidates: Label[], own: number): void => {
    const free = candidates.filter((l) => !placed.some((o) => overlap(o.box, l.box)) && !states.some((s) => onState(l.box, s)))
    const hits = ({ box: b }: Label): boolean =>
      [...starts, ...curves.flatMap((c, i) => (i === own ? [] : c))].some((p) => p.x > b.x0 && p.x < b.x1 && p.y > b.y0 && p.y < b.y1)
    placed.push(free.find((l) => !hits(l)) ?? free[0] ?? candidates[0])
  }

  for (const s of states) {
    if (!s.values.trim()) continue
    const lines = wrap(s.values, LABEL_CHARS)
    const height = LINE * (lines.length - 1)
    const half = label(0, 0, lines).box.x1
    place(
      [
        label(s.x, s.y + s.r + 18 + height, lines),
        label(s.x, s.y - s.r - 10, lines),
        label(s.x + s.r + half + 6, s.y + 5 + height / 2, lines),
        label(s.x - s.r - half - 6, s.y + 5 + height / 2, lines),
      ],
      -1,
    )
  }
  for (const [i, tr] of transitions.entries()) {
    const text = [tr.condition.trim(), tr.values.trim() && `/ ${tr.values.trim()}`].filter(Boolean).join(' ')
    if (!text) continue
    const lines = wrap(text, LABEL_CHARS)
    // the place of the editor first, then further and further up and down
    const shifts = [0, ...Array.from({ length: 60 }, (_, k) => (k % 2 ? 3 : -3) * (Math.floor(k / 2) + 1))]
    place(shifts.map((dy) => label(tr.x, tr.y - 10 + dy, lines)), i)
  }
  return placed
}

export function fsmSvg(fsm: Pick<Fsm, 'states' | 'transitions'>, title: string): string {
  const { states, transitions } = fsm
  const n = (v: number): string => String(Math.round(v * 10) / 10)
  const round = (p: P): P => ({ x: Math.round(p.x * 10) / 10, y: Math.round(p.y * 10) / 10 })
  const curves = transitions.map((tr) => transCurve(states[tr.from], states[tr.to], tr))
  const labels = placeLabels(fsm)
  const starts = states.filter((s) => s.initial).map(startArrow)

  const names = states.map((s) => ({ s, ...fitName(s) }))
  const boxes: Box[] = [
    ...labels.map((l) => l.box),
    ...states.map((s) => ({ x0: s.x - s.r, y0: s.y - s.r, x1: s.x + s.r, y1: s.y + s.r })),
    ...[...starts.flat(), ...curves.flatMap((c) => samples(c, 20))].map((p) => ({ x0: p.x, y0: p.y, x1: p.x, y1: p.y })),
  ]
  const x0 = Math.min(...boxes.map((b) => b.x0)) - MARGIN
  const y0 = Math.min(...boxes.map((b) => b.y0)) - MARGIN
  const w = Math.max(...boxes.map((b) => b.x1)) + MARGIN - x0
  const h = Math.max(...boxes.map((b) => b.y1)) + MARGIN - y0

  const text = (x: number, y: number, size: number, body: string, attrs = ''): string =>
    body && `<text x="${n(x)}" y="${n(y)}" font-size="${size}"${attrs}>${escapeXml(body)}</text>`
  const line = (d: string): string => `<path d="${d}" fill="none" stroke="#000000" stroke-width="2" marker-end="url(#arrow)"/>`

  return [
    '<?xml version="1.0" encoding="UTF-8"?>',
    `<svg xmlns="http://www.w3.org/2000/svg" width="${n(w)}" height="${n(h)}" viewBox="${n(x0)} ${n(y0)} ${n(w)} ${n(h)}">`,
    `<title>${escapeXml(title)}</title>`,
    '<defs><marker id="arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M0,0 L10,5 L0,10 z" fill="#000000"/></marker></defs>',
    `<rect x="${n(x0)}" y="${n(y0)}" width="${n(w)}" height="${n(h)}" fill="#ffffff"/>`,
    ...curves.map((c) => line(curvePath(c.map(round)))),
    ...starts.map((p) => line(`M${p.map((q) => `${n(q.x)},${n(q.y)}`).join(' L')}`)),
    // a white plate keeps a label readable where a line passes behind it
    ...labels.map(({ box: b }) => `<rect x="${n(b.x0)}" y="${n(b.y0)}" width="${n(b.x1 - b.x0)}" height="${n(b.y1 - b.y0)}" fill="#ffffff"/>`),
    ...states.map((s) => `<circle cx="${n(s.x)}" cy="${n(s.y)}" r="${n(s.r)}" fill="#ffffff" stroke="#000000" stroke-width="2.5"/>`),
    `<g fill="#000000" text-anchor="middle" font-family="${SANS}">`,
    ...names.flatMap(({ s, lines, size, cut }) => {
      // name and number together are centered in the circle
      const top = s.y - (lines.length * size * 1.2 + NUMBER) / 2
      return [
        // viewers show the full name when the mouse is over a cut one
        cut && `<g><title>${escapeXml(s.name)}</title>`,
        ...lines.map((l, i) => text(s.x, top + size * (1 + 1.2 * i), size, l, ' font-weight="bold"')),
        cut && '</g>',
        text(s.x, top + lines.length * size * 1.2 + 13, 13, String(s.number)),
      ]
    }),
    '</g>',
    `<g fill="#000000" text-anchor="middle" font-family="${MONO}">`,
    ...labels.flatMap((l) => l.lines.map((body, i) => text(l.x, l.box.y0 + LABEL_SIZE + LINE * i, LABEL_SIZE, body))),
    '</g>',
    '</svg>',
    '',
  ].filter(Boolean).join('\n')
}
