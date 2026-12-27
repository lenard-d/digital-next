import { expect, test } from '@playwright/test'
import { resolve } from 'node:path'
import { copyFileSync, mkdtempSync, readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { clickElement, command, elementIndex, launch, quit } from './app'

test('compare a move, jump to it and close without saving', async () => {
  const file = resolve(mkdtempSync(resolve(tmpdir(), 'dn-compare-')), 'majority.dig')
  copyFileSync(resolve(__dirname, '../../docs/demo/Mehrheit.dig'), file)
  const original = readFileSync(file, 'utf8')
  const { app, win } = await launch()
  try {
    await command(app, 'autoSave')
    await command(app, 'openPath', file)
    await clickElement(win, await elementIndex(win, 'And'))
    await win.keyboard.press('ArrowRight')
    await expect(win.locator('.tab.active')).toHaveClass(/modified/)
    await command(app, 'compareSaved')
    const sheet = win.locator('dialog.comparison')
    const diagrams = sheet.locator('svg.drawing')
    await expect(diagrams).toHaveCount(2)
    const overview = await diagrams.first().getAttribute('viewBox')
    for (const theme of ['light', 'dark'] as const) {
      await app.evaluate(({ nativeTheme }, value) => { nativeTheme.themeSource = value }, theme)
      await win.screenshot({ path: `test-results/compare-${theme}.png` })
    }
    await sheet.locator('button.diffMoved').first().press('Enter')
    await expect(diagrams.first()).not.toHaveAttribute('viewBox', overview!)
    await win.keyboard.press('Escape')
    await expect(sheet).toHaveCount(0)
    expect(readFileSync(file, 'utf8')).toBe(original)
    await command(app, 'undo')
    await expect(win.locator('.tab.active')).not.toHaveClass(/modified/)
  } finally {
    await quit(app)
  }
})
