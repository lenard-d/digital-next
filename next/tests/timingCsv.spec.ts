import { expect, test } from '@playwright/test'
import { existsSync, mkdtempSync, readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, quit } from './app'

test('save the measured values after stopping the simulation', async () => {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-timing-')), 'timing.csv')
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', resolve(__dirname, '../../docs/demo/Mehrheit.dig'))
    await command(app, 'simStart')
    await command(app, 'values')
    for (const label of ['A', 'B']) {
      await clickElement(win, await elementIndex(win, 'In', label))
      await expect(win.locator('.current tr').filter({ hasText: label }).locator('td')).toHaveText('1')
    }
    await expect(win.locator('.current tr').filter({ hasText: 'Y' }).locator('td')).toHaveText('1')
    await command(app, 'simStop')
    await app.evaluate(({ dialog }, filePath) => {
      dialog.showSaveDialog = async () => ({ canceled: false, filePath })
    }, file)
    await win.getByRole('button', { name: /CSV/ }).press('Enter')
    await expect.poll(() => existsSync(file)).toBe(true)
    const [header, ...rows] = readFileSync(file, 'utf8').trim().split('\n').map((line) => line.slice(1, -1).split('","'))
    expect(header[0]).toBe('step')
    expect(rows.map((row) => row[0])).toEqual(rows.map((_, i) => String(i)))
    expect(rows.length).toBeGreaterThanOrEqual(3)
    const y = header.indexOf('Y')
    expect(rows[0][y]).toBe('0')
    expect(rows.at(-1)?.[y]).toBe('1')
  } finally {
    await quit(app)
  }
})
