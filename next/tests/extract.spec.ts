import { expect, test } from '@playwright/test'
import { copyFileSync, cpSync, existsSync, mkdtempSync, readFileSync } from 'node:fs'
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
    await command(app, 'selectAll')
    await command(app, 'commandPalette')
    const palette = win.locator('.command-palette')
    const action = palette.getByRole('option', { name: /Create subcircuit from selection|Auswahl zur Unterschaltung/ })
    await action.click()
    const input = win.locator('#dn-prompt')
    await input.fill('Vote')
    await input.press('Enter')
    await expect.poll(() => elementIndex(win, 'Vote.dig')).toBeGreaterThanOrEqual(0)
    await expect(win.getByText(/Kept in the parent|In der Hauptschaltung geblieben/)).toBeVisible()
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

test('extract a processor multiplexer and refuse a splitter on a shared bus', async () => {
  const folder = mkdtempSync(resolve(tmpdir(), 'dn-processor-'))
  cpSync(resolve(__dirname, '../../src/main/dig/processor'), folder, { recursive: true })
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', resolve(folder, 'Processor.dig'))
    await clickElement(win, 2)
    await command(app, 'extract')
    const input = win.locator('#dn-prompt')
    await input.fill('Mux')
    await input.press('Enter')
    await expect.poll(() => elementIndex(win, 'Mux.dig')).toBeGreaterThanOrEqual(0)
    await expect(win.getByText(/New tunnels|Neue Tunnel/)).toBeVisible()
    await command(app, 'undo')
    expect(await elementIndex(win, 'Mux.dig')).toBe(-1)

    await clickElement(win, 10)
    await command(app, 'extract')
    await input.fill('Bus')
    await input.press('Enter')
    await expect(win.getByText(/tri-state|Tri-State/i)).toBeVisible()
    expect(existsSync(resolve(folder, 'Bus.dig'))).toBe(false)
  } finally {
    await quit(app)
  }
})
