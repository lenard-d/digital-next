import { expect, test, type Page } from '@playwright/test'
import { mkdtempSync, realpathSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, sep } from 'node:path'
import { command, elementIndex, launch, pin, quit } from './app'

async function place(win: Page, query: string, x: number, y: number): Promise<void> {
  const box = (await win.locator('.canvas').boundingBox())!
  await win.locator('#dn-palette-search').fill(query)
  await win.locator('.palette-item').first().click()
  await win.mouse.click(box.x + x, box.y + y)
  await expect(win.locator('.ghost')).toHaveCount(0)
}

test('a saved circuit is a part at once, also in the next new circuit of its folder', async () => {
  const folder = realpathSync(mkdtempSync(join(tmpdir(), 'dn-folder-')))
  const { app, win } = await launch()
  try {
    await app.evaluate(({ dialog }, target) => {
      const g = globalThis as unknown as { suggested: string[] }
      g.suggested = []
      dialog.showSaveDialog = (async (...args: unknown[]) => {
        const path = (args[args.length - 1] as { defaultPath: string }).defaultPath
        g.suggested.push(path)
        return { canceled: false, filePath: g.suggested.length === 1 ? target : path }
      }) as unknown as typeof dialog.showSaveDialog
    }, join(folder, 'Halbaddierer.dig'))
    const search = win.locator('#dn-palette-search')
    const parts = win.locator('.palette-item')

    await command(app, 'new')
    await place(win, 'And', 300, 200)
    await command(app, 'save')
    await search.fill('Halbaddierer')
    await expect(parts).toHaveCount(1)

    await command(app, 'new')
    await place(win, 'Halbaddierer', 300, 200)
    expect(await elementIndex(win, 'Halbaddierer.dig')).toBe(0)
    // The dialog starts in the folder of the parts, so the new circuit finds them again.
    await command(app, 'save')
    const suggested = await app.evaluate(() => (globalThis as unknown as { suggested: string[] }).suggested)
    expect(suggested[1].startsWith(folder + sep)).toBe(true)
    await expect(win.locator('.tab.active')).not.toHaveClass(/modified/)
  } finally {
    await quit(app)
  }
})

test('a fast pull down from a pin runs down first', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'new')
    await place(win, 'And', 300, 200)
    await place(win, 'Or', 460, 360)
    const a = await pin(win, 0, 2)
    const b = await pin(win, 1, 0)
    // The first event is already far away from the pin.
    await win.mouse.move(a.x, a.y)
    await win.mouse.down()
    await win.mouse.move(a.x + 2, a.y + (b.y - a.y) / 2)
    await win.mouse.move(b.x, b.y, { steps: 3 })
    await win.mouse.up()
    const wires = (): Promise<{ x1: number; y1: number; x2: number; y2: number }[]> =>
      win.evaluate(() => {
        type S = { activeId: number; docs: { id: number; snapshot: { wires: { x1: number; y1: number; x2: number; y2: number }[] } }[] }
        const s = (window as unknown as { __dnState: () => S }).__dnState()
        return s.docs.find((d) => d.id === s.activeId)!.snapshot.wires
      })
    await expect.poll(async () => (await wires()).length).toBe(2)
    const start = await win.evaluate(() => {
      type S = { activeId: number; docs: { id: number; snapshot: { elements: { pins: number[][] }[] } }[] }
      const s = (window as unknown as { __dnState: () => S }).__dnState()
      return s.docs.find((d) => d.id === s.activeId)!.snapshot.elements[0].pins[2]
    })
    const first = (await wires()).find((w) => (w.x1 === start[0] && w.y1 === start[1]) || (w.x2 === start[0] && w.y2 === start[1]))!
    expect(first.x1).toBe(first.x2)
  } finally {
    await quit(app)
  }
})

test('an empty test shows an example, and a test that cannot run shows no numbers', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'new')
    await place(win, 'Testcase', 300, 200)
    const data = win.locator('#attr-Testdata')
    await expect(data).toHaveValue('')
    await expect(data).toHaveAttribute('placeholder', /^A B {2}Y\n0 0 {2}0/)
    await command(app, 'runTests')
    await expect(win.locator('.test-error')).toBeVisible()
    await expect(win.locator('.test-head .muted')).toHaveText(/^(Fehlgeschlagen|Failed)$/)
  } finally {
    await quit(app)
  }
})
