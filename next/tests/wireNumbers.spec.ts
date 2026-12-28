import { expect, test, type ElectronApplication, type Page } from '@playwright/test'
import { mkdtempSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { command, drag, launch, quit } from './app'

/** What a selected wire is after an edit that puts the wires of the circuit into another order. */

type Line = { x1: number; y1: number; x2: number; y2: number }

/** The long wire is 200 wide, the short wire 100. */
const LONG: Line = { x1: 200, y1: 100, x2: 400, y2: 100 }
const SHORT: Line = { x1: 200, y1: 200, x2: 300, y2: 200 }

/** The wires in the active tab as "width@y", sorted by y. */
async function wires(win: Page): Promise<string[]> {
  const lines = await win.evaluate(() => {
    type S = { activeId: number; docs: { id: number; snapshot: { wires: Line[] } }[] }
    const s = (window as unknown as { __dnState: () => S }).__dnState()
    return s.docs.find((d) => d.id === s.activeId)!.snapshot.wires.map(({ x1, y1, x2, y2 }) => ({ x1, y1, x2, y2 }))
  })
  return lines.sort((a, b) => a.y1 - b.y1).map((w) => `${w.x2 - w.x1}@${w.y1}`)
}

/** Screen position of a point in the circuit. */
async function screen(win: Page, x: number, y: number): Promise<{ x: number; y: number }> {
  const canvas = (await win.locator('.canvas').boundingBox())!
  const view = await win.evaluate(() => {
    type S = { activeId: number; docs: { id: number; view: { x: number; y: number; scale: number } }[] }
    const s = (window as unknown as { __dnState: () => S }).__dnState()
    return s.docs.find((d) => d.id === s.activeId)!.view
  })
  return { x: canvas.x + x * view.scale + view.x, y: canvas.y + y * view.scale + view.y }
}

/** Opens a circuit with two wires and drags the long one past the short one. It stays selected. */
async function moveLongWire(): Promise<{ app: ElectronApplication; win: Page }> {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-wires-')), 'Wires.dig')
  const wire = (w: Line): string => `<wire><p1 x="${w.x1}" y="${w.y1}"/><p2 x="${w.x2}" y="${w.y2}"/></wire>`
  writeFileSync(
    file,
    `<?xml version="1.0" encoding="utf-8"?>
<circuit><version>2</version><attributes/><visualElements/><wires>${wire(LONG)}${wire(SHORT)}</wires><measurementOrdering/></circuit>`,
  )
  const { app, win } = await launch()
  await command(app, 'openPath', file)
  for (let i = 0; i < 3; i++) await command(app, 'zoomOut') // room for the move
  const from = await screen(win, 350, 100)
  await win.mouse.click(from.x, from.y)
  await drag(win, from, await screen(win, 350, 300))
  await expect.poll(() => wires(win)).toEqual(['100@200', '200@300'])
  return { app, win }
}

test('Delete after a move removes the moved wire', async () => {
  const { app, win } = await moveLongWire()
  await win.keyboard.press('Delete')
  await expect.poll(async () => (await wires(win)).length).toBe(1)
  expect(await wires(win)).toEqual(['100@200'])
  await quit(app)
})

test('an arrow key after a move moves the same wire again', async () => {
  const { app, win } = await moveLongWire()
  await win.keyboard.press('ArrowDown')
  await expect.poll(() => wires(win)).not.toEqual(['100@200', '200@300'])
  expect(await wires(win)).toEqual(['100@200', '200@320'])
  await quit(app)
})

test('Copy after a move copies the moved wire', async () => {
  const { app } = await moveLongWire()
  await command(app, 'copy')
  const text = await app.evaluate(({ clipboard }) => clipboard.readText())
  expect(text).toContain('y="300"')
  expect(text).not.toContain('y="200"')
  await quit(app)
})

test('Cut after a move removes the moved wire', async () => {
  const { app, win } = await moveLongWire()
  await win.keyboard.press('ControlOrMeta+x')
  await expect.poll(async () => (await wires(win)).length).toBe(1)
  expect(await wires(win)).toEqual(['100@200'])
  await quit(app)
})

test('Duplicate after a move duplicates the moved wire', async () => {
  const { app, win } = await moveLongWire()
  await command(app, 'duplicate')
  const target = await screen(win, 300, 400)
  await win.mouse.move(target.x, target.y)
  await win.mouse.click(target.x, target.y)
  await expect.poll(async () => (await wires(win)).length).toBe(3)
  expect((await wires(win)).map((w) => w.split('@')[0]).sort()).toEqual(['100', '200', '200'])
  await quit(app)
})
