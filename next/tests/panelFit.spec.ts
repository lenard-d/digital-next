import { expect, test, type Page } from '@playwright/test'
import { copyFileSync, mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { command, drag, launch, quit } from './app'

/** True if the drawing ends inside the canvas. */
const lowestPart = async (win: Page): Promise<number> => {
  const canvas = (await win.locator('.canvas').boundingBox())!
  const bottoms = await win.locator('.elements > g').evaluateAll((all) => all.map((e) => e.getBoundingClientRect().bottom))
  return Math.max(...bottoms) - (canvas.y + canvas.height)
}
const view = (win: Page): Promise<unknown> =>
  win.evaluate(() => {
    const s = (window as unknown as { __dnState: () => { activeId: number; docs: { id: number; view: unknown }[] } }).__dnState()
    return s.docs.find((d) => d.id === s.activeId)!.view
  })

test('the test panel does not cover a circuit that was fully visible', async () => {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-panel-')), 'FullAdder.dig')
  copyFileSync(resolve(__dirname, '../../src/main/dig/combinatorial/FullAdder.dig'), file)
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', file)
    await expect(win.locator('.elements > g').first()).toBeVisible()
    expect(await lowestPart(win)).toBeLessThan(0)
    await command(app, 'runTests')
    await expect(win.locator('.test-summary')).toBeVisible()
    await expect.poll(() => lowestPart(win)).toBeLessThan(0)
    await win.screenshot({ path: 'test-results/panel-fit.png' })

    // A part that the user zoomed to stays where it is.
    await command(app, 'togglePanel')
    await expect(win.locator('.bottom-panel')).toHaveCount(0)
    for (let i = 0; i < 6; i++) await command(app, 'zoomIn')
    const before = await view(win)
    await command(app, 'togglePanel')
    await expect(win.locator('.bottom-panel')).toBeVisible()
    await win.waitForTimeout(200)
    expect(await view(win)).toEqual(before)
  } finally {
    await quit(app)
  }
})

test('the table of a state machine shows its signals as on paper', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'fsm')
    const canvas = win.locator('.fsm-canvas')
    await canvas.dblclick({ position: { x: 200, y: 200 } })
    await expect(win.locator('.fsm-state')).toHaveCount(1)
    await canvas.dblclick({ position: { x: 480, y: 200 } })
    await expect(win.locator('.fsm-state')).toHaveCount(2)
    const [a, b] = await win.locator('.fsm-state .fsm-circle').evaluateAll((all) => all.map((e) => e.getBoundingClientRect()).map((r) => ({ x: r.x, y: r.y + r.height / 2, width: r.width })))
    await drag(win, { x: a.x + a.width - 4, y: a.y }, { x: b.x + b.width / 2, y: b.y })
    await expect(win.locator('.fsm-trans')).toHaveCount(1)
    await win.locator('.fsm-props input').first().fill('E')
    await win.locator('.fsm-props input').first().press('Enter')
    await expect(win.locator('.fsm-label')).toContainText('E')
    await win.locator('.titlebar .toolbar button.primary').click()
    await expect(win.locator('.analysis .col-name')).toHaveText(['Z₀ⁿ', 'E', 'Z₀ⁿ⁺¹'])
    await win.screenshot({ path: 'test-results/signal-names.png' })
  } finally {
    await quit(app)
  }
})
