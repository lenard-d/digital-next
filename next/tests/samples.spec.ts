import { expect, test } from '@playwright/test'
import { copyFileSync, mkdtempSync, readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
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

/** Opens a copy of the example, rotates everything and starts the simulation. The change is not saved yet. */
async function startChanged(env?: Record<string, string>) {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-samples-')), 'Mehrheit.dig')
  copyFileSync(resolve(__dirname, '../../docs/demo/Mehrheit.dig'), file)
  const { app, win } = await launch(env)
  await command(app, 'openPath', file)
  await command(app, 'selectAll')
  await command(app, 'rotate')
  await expect(win.locator('.tab.active')).toHaveClass(/modified/)
  await command(app, 'simStart')
  await command(app, 'values')
  await expect(win.locator('.timing[role=slider]')).toBeVisible()
  return { app, win, file, original: readFileSync(file, 'utf8') }
}

test('a save during the simulation keeps the measured values', async () => {
  const { app, win, file, original } = await startChanged({ DN_AUTO_SAVE_DELAY_MS: '600000' })
  try {
    const diagram = win.locator('.timing[role=slider]')
    await clickElement(win, await elementIndex(win, 'In', 'A'))
    await expect(diagram).toHaveAttribute('aria-valuemax', '2')
    await diagram.press('Home')
    await command(app, 'save')
    expect(readFileSync(file, 'utf8')).not.toBe(original)
    await expect(win.locator('.tab.active')).not.toHaveClass(/modified/)
    await expect(win.locator('.sample-view svg')).toBeVisible()
    await expect(diagram).toHaveAttribute('aria-valuemax', '2')
    await expect(win.locator('.simbar')).toBeVisible()
  } finally {
    await quit(app)
  }
})

test('auto save after Stop keeps the past step, an edit removes it', async () => {
  const { app, win, file, original } = await startChanged()
  try {
    const diagram = win.locator('.timing[role=slider]')
    await command(app, 'simStop')
    await expect.poll(() => readFileSync(file, 'utf8')).not.toBe(original)
    await expect(win.locator('.tab.active')).not.toHaveClass(/modified/)
    await diagram.press('Home')
    await expect(win.locator('.sample-view svg')).toBeVisible()
    await command(app, 'undo')
    await expect(win.locator('.sample-view')).toHaveCount(0)
    await expect(diagram).toHaveCount(0)
  } finally {
    await quit(app)
  }
})

test('Escape leaves the past step first and stops the simulation only then', async () => {
  const { app, win } = await startChanged()
  try {
    await win.locator('.timing[role=slider]').press('Home')
    const past = win.locator('.sample-view')
    await past.locator('svg').click()
    await win.evaluate(() => (document.activeElement as HTMLElement | null)?.blur())
    await win.keyboard.press('Escape')
    await expect(past).toHaveCount(0)
    await expect(win.locator('.simbar')).toBeVisible()
    await win.keyboard.press('Escape')
    await expect(win.locator('.simbar')).toHaveCount(0)
  } finally {
    await quit(app)
  }
})
