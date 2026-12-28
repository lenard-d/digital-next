import { expect, test } from '@playwright/test'
import { copyFileSync, mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { command, launch, quit } from './app'

const EXAMPLES = resolve(__dirname, '../../src/main/dig')

test('shows the longest path in the circuit until it is closed or the circuit changes', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', resolve(EXAMPLES, 'processor/Processor.dig'))
  await expect(win.locator('.elements > g')).not.toHaveCount(0)
  const bar = win.locator('.path-bar')
  const lines = win.locator('.path-marks line')
  await command(app, 'pathLen')
  await expect(bar).toContainText('11')
  await expect(bar).toContainText('PC →')
  await expect(lines).not.toHaveCount(0)

  // The last number in the circuit is the total.
  const counts = await win.locator('.path-count text').allTextContents()
  expect(Math.max(...counts.join().split(/\D+/).map(Number))).toBe(11)

  await win.keyboard.press('Escape')
  await expect(bar).toHaveCount(0)
  await expect(lines).toHaveCount(0)

  // An edit makes the marks wrong, so they go away.
  await command(app, 'pathLen')
  await expect(bar).toHaveCount(1)
  await command(app, 'selectAll')
  await command(app, 'rotate')
  await expect(bar).toHaveCount(0)

  // A latch has a loop and no longest path.
  await command(app, 'openPath', resolve(EXAMPLES, 'sequential/RS.dig'))
  await expect(win.locator('.elements > g')).not.toHaveCount(0)
  await command(app, 'pathLen')
  await expect(win.locator('.path-marks.loop > rect')).toHaveCount(2)
  await expect(win.locator('.path-count')).toHaveCount(0)
  await win.locator('.path-bar button').click()
  await expect(win.locator('.path-marks')).toHaveCount(0)

  await command(app, 'openPath', resolve(EXAMPLES, 'pld/WiredOr.dig'))
  await expect(win.locator('.elements > g')).not.toHaveCount(0)
  await command(app, 'pathLen')
  await expect(win.locator('.toast')).toHaveCount(1)
  await expect(bar).toHaveCount(0)
  await quit(app)
})

test('auto save does not hide the path, and an edit removes it for good', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'dn-path-'))
  copyFileSync(resolve(EXAMPLES, 'combinatorial/HalfAdder.dig'), join(dir, 'HalfAdder.dig'))
  const { app, win } = await launch()
  await command(app, 'openPath', join(dir, 'HalfAdder.dig'))
  await expect(win.locator('.elements > g')).not.toHaveCount(0)
  const tab = win.locator('.tab.active')
  const bar = win.locator('.path-bar')
  await command(app, 'selectAll')
  await win.keyboard.press('ArrowRight')
  await expect(tab).toHaveClass(/modified/)
  await command(app, 'pathLen')
  await expect(bar).toHaveCount(1)
  await expect(tab).not.toHaveClass(/modified/)
  await expect(bar).toHaveCount(1)

  await win.keyboard.press('ArrowRight')
  await expect(bar).toHaveCount(0)
  await expect(tab).not.toHaveClass(/modified/)
  await expect(bar).toHaveCount(0)
  await quit(app)
  rmSync(dir, { recursive: true })
})
