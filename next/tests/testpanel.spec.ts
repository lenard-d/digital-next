import { expect, test } from '@playwright/test'
import { copyFileSync, mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { command, launch, quit } from './app'

const PASSING = resolve(__dirname, '../../src/test/resources/dig/test/splitter/splitter1.dig')

test('test results are marked as out of date after an edit, but not after a save', async () => {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-testpanel-')), 'Splitter.dig')
  copyFileSync(PASSING, file)
  const { app, win } = await launch()
  await command(app, 'autoSave')
  await command(app, 'openPath', file)
  const passed = win.locator('.test-summary.ok')
  await command(app, 'runTests')
  await expect(passed).toBeVisible()
  await command(app, 'save')
  await expect(passed).toBeVisible()

  await command(app, 'selectAll')
  await command(app, 'delete')
  await expect(win.locator('.tests.stale')).toBeVisible()
  await expect(passed).toHaveCount(0)

  await command(app, 'undo')
  await command(app, 'runTests')
  await expect(passed).toBeVisible()
  await quit(app)
})
