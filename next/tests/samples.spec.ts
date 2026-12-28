import { expect, test } from '@playwright/test'
import { resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, quit } from './app'

test('inspect a past step during simulation and after Stop', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', resolve(__dirname, '../../docs/demo/Mehrheit.dig'))
    await command(app, 'simStart')
    await command(app, 'values')
    const diagram = win.locator('.timing[role=slider]')
    await expect(diagram).toBeVisible()
    const original = await win.locator('.data-table.current td').allTextContents()
    await clickElement(win, await elementIndex(win, 'In', 'A'))
    await expect.poll(() => win.locator('.data-table.current td').allTextContents()).not.toEqual(original)
    const present = await win.locator('.data-table.current td').allTextContents()
    await diagram.click({ position: { x: 97, y: 12 } })
    const past = win.locator('.sample-view')
    await expect(past.locator('svg')).toBeVisible()
    await expect(win.locator('.data-table.current td')).toHaveText(original)
    const before = await past.locator('[style*="wire-high"]').count()
    await diagram.press('End')
    await expect.poll(() => past.locator('[style*="wire-high"]').count()).toBeGreaterThan(before)
    await past.locator('button').click()
    await expect(win.locator('.data-table.current td')).toHaveText(present)
    await command(app, 'simStop')
    await diagram.press('Home')
    await expect(past.locator('svg')).toBeVisible()
    await expect(win.locator('.data-table.current td')).toHaveText(original)
    await diagram.press('Escape')
    await expect(win.locator('.canvas')).toBeVisible()
  } finally {
    await quit(app)
  }
})
