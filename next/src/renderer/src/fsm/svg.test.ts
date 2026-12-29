import { describe, expect, it } from 'vitest'
import { fitName, fsmSvg, placeLabels, wrap } from './svg'

const state = (x: number, y: number, name = 'S', values = '') => ({ name, number: 0, values, initial: false, defaultDC: false, x, y, r: 70 })
const trans = (from: number, to: number, x: number, y: number, condition: string, values = '') => ({ from, to, condition, values, x, y })

describe('state diagram as SVG', () => {
  it('keeps the labels of several transitions at the same place apart', () => {
    const labels = placeLabels({
      states: [state(0, 0), state(400, 0)],
      transitions: ['A', 'B', 'C', 'A & !B & C | D & E & !F & G'].map((c) => trans(0, 1, 200, 0, c)),
    }).map((l) => l.box)
    expect(labels).toHaveLength(4)
    for (const [i, a] of labels.entries())
      for (const b of labels.slice(i + 1)) expect(a.y1 <= b.y0 || b.y1 <= a.y0 || a.x1 <= b.x0 || b.x1 <= a.x0).toBe(true)
  })

  it('moves a long label off the states', () => {
    const [{ box }] = placeLabels({ states: [state(0, 0), state(200, 0)], transitions: [trans(0, 1, 100, 0, 'Eingang & !Freigabe')] })
    for (const x of [0, 200]) {
      const dx = Math.max(box.x0, Math.min(x, box.x1)) - x
      const dy = Math.max(box.y0, Math.min(0, box.y1))
      expect(Math.hypot(dx, dy)).toBeGreaterThanOrEqual(70)
    }
  })

  it('escapes text and leaves out characters that XML does not allow', () => {
    const svg = fsmSvg({ states: [state(0, 0, 'Grün <&> "x"\u0001\ud800')], transitions: [] }, 'a&b')
    expect(svg).toContain('>Grün &lt;&amp;&gt;')
    expect(svg).toContain('<title>a&amp;b</title>')
    expect(svg).not.toMatch(/[\u0001\ud800]/)
  })

  it('shows the whole diagram, also a loop and a label far outside of the states', () => {
    const svg = fsmSvg({ states: [state(0, 0)], transitions: [trans(0, 0, 0, -400, 'A')] }, '')
    const [, , y0, , h] = svg.match(/viewBox="(\S+) (\S+) (\S+) (\S+)"/)!.map(Number)
    expect(y0).toBeLessThan(-420)
    expect(y0 + h).toBeGreaterThan(70)
  })

  it('wraps at spaces and keeps every word', () => {
    expect(wrap('A & !B | C', 6)).toEqual(['A & !B', '| C'])
    expect(wrap('Donaudampfschiff ab', 6)).toEqual(['Donaudampfschiff', 'ab'])
  })

  it('makes a long name smaller, then breaks a word, and keeps all of it', () => {
    expect(fitName({ name: 'Warten', r: 70 })).toEqual({ lines: ['Warten'], size: 17, cut: false })
    for (const name of ['Warten auf Freigabe', 'Donaudampfschifffahrtsgesellschaft', 'Tür öffnen und auf die Bestätigung warten']) {
      const { lines, size, cut } = fitName({ name, r: 70 })
      expect(cut).toBe(false)
      expect(size).toBeGreaterThanOrEqual(11)
      expect(lines.join('').replace(/ /g, '')).toBe(name.replace(/ /g, ''))
    }
  })

  it('cuts a name that is too long to read, inside the circle, and keeps the full name as a title', () => {
    for (const name of ['A'.repeat(300), 'Warten & prüfen '.repeat(20).trim()]) {
      const svg = fsmSvg({ states: [state(0, 0, name)], transitions: [] }, '')
      const lines = [...svg.matchAll(/<text x="0" y="([^"]+)" font-size="(\d+)"[^>]*>([^<]+)<\/text>/g)]
      expect(lines.at(-2)![3]).toMatch(/…$/)
      expect(lines.at(-1)![3]).toBe('0')
      expect(lines.every((m) => Math.abs(Number(m[1])) < 65 && Number(m[2]) >= 11)).toBe(true)
      expect(svg).toContain(`<title>${name.replace(/&/g, '&amp;')}</title>`)
    }
    expect(fitName({ name: 'Zustand', r: 5 }).lines).toEqual(['…'])
  })
})
