import { expect, test } from '@playwright/test'
import { copyFileSync, existsSync, mkdtempSync, readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, quit } from './app'

test('extract four gates, undo in one step and keep the new file', async () => {
  const folder = mkdtempSync(resolve(tmpdir(), 'dn-extract-'))
  const file = resolve(folder, 'Majority.dig')
  const child = resolve(folder, 'Vote.dig')
  copyFileSync(resolve(__dirname, '../../docs/demo/Mehrheit.dig'), file)
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', file)
    await clickElement(win, 1)
    await win.keyboard.down('Shift')
    for (const index of [2, 3, 4]) await clickElement(win, index)
    await win.keyboard.up('Shift')
    await command(app, 'commandPalette')
    const palette = win.locator('.command-palette')
    const action = palette.getByRole('option', { name: /Create subcircuit from selection|Auswahl zur Unterschaltung/ })
    await action.click()
    const input = win.locator('#dn-prompt')
    await input.fill('Vote')
    await input.press('Enter')
    await expect.poll(() => elementIndex(win, 'Vote.dig')).toBeGreaterThanOrEqual(0)
    expect(await elementIndex(win, 'And')).toBe(-1)
    expect(existsSync(child)).toBe(true)
    const saved = readFileSync(child, 'utf8')
    await command(app, 'undo')
    expect(await elementIndex(win, 'And')).toBe(2)
    expect(await elementIndex(win, 'Vote.dig')).toBe(-1)
    expect(readFileSync(child, 'utf8')).toBe(saved)
  } finally {
    await quit(app)
  }
})
