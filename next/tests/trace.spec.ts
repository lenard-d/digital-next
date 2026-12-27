import { expect, test } from '@playwright/test'
import { resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, quit } from './app'

test('trace a live wire by click and keyboard without toggling an input', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', resolve(__dirname, '../../docs/demo/Mehrheit.dig'))
    await command(app, 'simStart')
    await expect(win.locator('.simbar')).toBeVisible()
    await clickElement(win, await elementIndex(win, 'In', 'A'))
    const high = win.locator('.wires [style*="wire-high"]')
    await expect.poll(() => high.count()).toBeGreaterThan(0)
    const before = await high.count()
    const line = await win.locator('.wires > g').first().boundingBox()
    if (!line) throw new Error('Wire is not visible')
    await win.mouse.click(line.x + line.width / 2, line.y + line.height / 2)
    const panel = win.locator('.wire-trace')
    await expect(panel.getByRole('list')).toContainText('In A')
    await expect(win.locator('.selection rect')).toHaveCount(1)
    await expect(high).toHaveCount(before)
    await panel.getByRole('spinbutton').press('Escape')
    await expect(win.locator('.selection rect')).toHaveCount(0)
    await panel.getByRole('spinbutton').fill('7')
    await expect(win.locator('.selection line')).toHaveCount(1)
    await panel.getByRole('spinbutton').press('Enter')
    await expect(panel.getByRole('list')).toContainText('Or')
    await expect(high).toHaveCount(before)
    for (const theme of ['light', 'dark'] as const) {
      await app.evaluate(({ nativeTheme }, value) => { nativeTheme.themeSource = value }, theme)
      await win.screenshot({ path: `test-results/trace-${theme}.png` })
    }
    await expect(panel.getByRole('listitem').first()).toContainText('= 0')
    await clickElement(win, await elementIndex(win, 'In', 'B'))
    await clickElement(win, await elementIndex(win, 'In', 'C'))
    await expect(panel.getByRole('listitem').first()).toContainText('= 1')
    await win.setViewportSize({ width: 900, height: 640 })
    const bounds = (await panel.boundingBox())!
    const canvas = (await win.locator('.canvas').boundingBox())!
    expect(bounds.height).toBeLessThan(canvas.height * 0.35)
    await command(app, 'simStop')
    await expect(panel).toHaveCount(0)
  } finally {
    await quit(app)
  }
})
