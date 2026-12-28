import { expect, test } from '@playwright/test'
import { resolve } from 'node:path'
import { copyFileSync, mkdtempSync, readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { clickElement, command, elementIndex, launch, quit } from './app'

test('compare an auto-saved move with the opened version and jump to it', async () => {
  const file = resolve(mkdtempSync(resolve(tmpdir(), 'dn-compare-')), 'majority.dig')
  copyFileSync(resolve(__dirname, '../../docs/demo/Mehrheit.dig'), file)
  const original = readFileSync(file, 'utf8')
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', file)
    await clickElement(win, await elementIndex(win, 'And'))
    await win.keyboard.press('ArrowRight')
    // Auto save is on, as it is for a new user. The opened version is still there to compare with.
    await expect.poll(() => readFileSync(file, 'utf8')).not.toBe(original)
    const saved = readFileSync(file, 'utf8')
    await command(app, 'compareOpened')
    const sheet = win.locator('dialog.comparison')
    const diagrams = sheet.locator('svg.drawing')
    await expect(diagrams).toHaveCount(2)
    const overview = await diagrams.first().getAttribute('viewBox')
    for (const theme of ['light', 'dark'] as const) {
      await app.evaluate(({ nativeTheme }, value) => { nativeTheme.themeSource = value }, theme)
      await win.screenshot({ path: `test-results/compare-${theme}.png` })
    }
    // The hint is above the list, so a long list does not hide it.
    const hint = (await sheet.getByText(/Identical parts without a label|Gleiche Bauteile ohne Label/).boundingBox())!
    expect(hint.y).toBeLessThan((await sheet.locator('.compare-list button').first().boundingBox())!.y)
    await sheet.locator('button.diffMoved').first().press('Enter')
    await expect(diagrams.first()).not.toHaveAttribute('viewBox', overview!)
    await win.keyboard.press('Escape')
    await expect(sheet).toHaveCount(0)
    expect(readFileSync(file, 'utf8')).toBe(saved)
  } finally {
    await quit(app)
  }
})
