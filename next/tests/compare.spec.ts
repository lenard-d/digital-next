import { expect, test } from '@playwright/test'
import { resolve } from 'node:path'
import { copyFileSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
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

test('a second comparison replaces the first while a difference is chosen', async () => {
  const folder = mkdtempSync(resolve(tmpdir(), 'dn-compare-'))
  const circuit = (name: string, wires: string): string => {
    const file = resolve(folder, name)
    writeFileSync(file, `<circuit><version>2</version><attributes/><visualElements/><wires>${wires}</wires></circuit>`)
    return file
  }
  const files = [circuit('wire.dig', '<wire><p1 x="0" y="0"/><p2 x="100" y="0"/></wire>'), circuit('empty.dig', '')]
  const { app, win } = await launch()
  try {
    // The dialog for the file answers at once with the next file.
    await app.evaluate(({ dialog }, paths) => {
      dialog.showOpenDialog = (async () => ({ canceled: false, filePaths: [paths.shift()!] })) as unknown as typeof dialog.showOpenDialog
    }, files)
    await command(app, 'new')
    await command(app, 'compareFile')
    const sheet = win.locator('dialog.comparison')
    await sheet.locator('button.diffRemoved').click()
    await expect(sheet.locator('button.diffRemoved')).toHaveAttribute('aria-pressed', 'true')
    await command(app, 'compareFile')
    await expect(sheet.getByRole('heading', { name: 'empty.dig' })).toBeVisible()
    await expect(sheet.locator('.compare-list button')).toHaveCount(0)
    await expect(sheet.getByRole('status')).toBeVisible()
  } finally {
    await quit(app)
  }
})
