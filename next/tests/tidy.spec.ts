import { expect, test, type Page } from '@playwright/test'
import { copyFileSync, mkdtempSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { clickElement, command, drag, elementIndex, launch, quit } from './app'

/** Two inputs, a gate and an output. No wire is straight. */
function crooked(): string {
  const part = (name: string, x: number, y: number): string =>
    `<visualElement><elementName>${name}</elementName><elementAttributes/><pos x="${x}" y="${y}"/></visualElement>`
  const wire = (x1: number, y1: number, x2: number, y2: number): string =>
    `<wire><p1 x="${x1}" y="${y1}"/><p2 x="${x2}" y="${y2}"/></wire>`
  const file = join(mkdtempSync(join(tmpdir(), 'dn-tidy-')), 'Crooked.dig')
  writeFileSync(file, `<circuit><version>2</version><attributes/>
    <visualElements>${part('In', 0, 0)}${part('In', 0, 60)}${part('And', 200, 60)}${part('Out', 400, 0)}</visualElements>
    <wires>${wire(0, 0, 200, 60)}${wire(0, 60, 200, 100)}${wire(260, 80, 400, 0)}</wires></circuit>`)
  return file
}

type Drawing = { places: number[][]; slanted: number }

/** The places of all pins, and the number of wires that are neither horizontal nor vertical. */
async function drawing(win: Page): Promise<Drawing> {
  return win.evaluate(() => {
    type S = { activeId: number; docs: { id: number; snapshot: { elements: { pins: number[][] }[]; wires: { x1: number; y1: number; x2: number; y2: number }[] } }[] }
    const s = (window as unknown as { __dnState: () => S }).__dnState()
    const { elements, wires } = s.docs.find((d) => d.id === s.activeId)!.snapshot
    return {
      places: elements.flatMap((e) => e.pins),
      slanted: wires.filter((w) => w.x1 !== w.x2 && w.y1 !== w.y2).length,
    }
  })
}

const button = (win: Page) => win.getByRole('button', { name: /^(Tidy|Aufräumen)$/ })

test('tidy arranges the circuit, a second click finds nothing, and one undo brings it back', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'autoSave')
    await command(app, 'openPath', crooked())
    const before = await drawing(win)
    expect(before.slanted).toBe(3)
    await win.screenshot({ path: 'test-results/tidy-before.png' })
    await button(win).click()
    await expect.poll(async () => (await drawing(win)).slanted).toBe(0)
    const after = await drawing(win)
    for (const theme of ['light', 'dark'] as const) {
      await app.evaluate(({ nativeTheme }, value) => { nativeTheme.themeSource = value }, theme)
      await win.screenshot({ path: `test-results/tidy-${theme}.png` })
    }
    await command(app, 'tidy')
    await expect(win.locator('.toast')).toHaveText(/no better layout|keine bessere Anordnung/)
    expect(await drawing(win)).toEqual(after)
    await command(app, 'undo')
    expect(await drawing(win)).toEqual(before)
    await expect(win.locator('.tab.active')).not.toHaveClass(/modified/)
  } finally {
    await quit(app)
  }
})

test('tidy moves only the selected part, also directly after text was typed', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', crooked())
    const before = await drawing(win)
    await clickElement(win, 3)
    await win.locator('#attr-Label').fill('New')
    await button(win).click()
    await expect.poll(async () => (await drawing(win)).slanted).toBe(2)
    const after = await drawing(win)
    expect(after.places.slice(0, -1)).toEqual(before.places.slice(0, -1))
    await expect(win.locator('#attr-Label')).toHaveValue('New')
  } finally {
    await quit(app)
  }
})

test('tidy keeps a new subcircuit connected', async () => {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-tidy-')), 'Majority.dig')
  copyFileSync(resolve(__dirname, '../../docs/demo/Mehrheit.dig'), file)
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', file)
    await command(app, 'selectAll')
    await command(app, 'extract')
    await win.locator('#dn-prompt').fill('Vote')
    await win.locator('#dn-prompt').press('Enter')
    await expect.poll(() => elementIndex(win, 'Vote.dig')).toBeGreaterThanOrEqual(0)
    await win.keyboard.press('Escape')
    // The output takes its wire with it.
    const box = (await win.locator('.elements > g').nth(await elementIndex(win, 'Out')).boundingBox())!
    const from = { x: box.x + 12, y: box.y + box.height / 2 }
    await drag(win, from, { x: from.x, y: from.y - 90 })
    const messy = await drawing(win)
    await win.keyboard.press('Escape')
    await win.screenshot({ path: 'test-results/tidy-subcircuit-before.png' })
    await command(app, 'tidy')
    await expect.poll(async () => (await drawing(win)).places).not.toEqual(messy.places)
    await win.screenshot({ path: 'test-results/tidy-subcircuit.png' })
    expect((await drawing(win)).slanted).toBe(0)
    await expect(win.locator('.toast.error')).toHaveCount(0)
    expect(await elementIndex(win, 'Vote.dig')).toBeGreaterThanOrEqual(0)
  } finally {
    await quit(app)
  }
})
