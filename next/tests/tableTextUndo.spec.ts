import { expect, test } from '@playwright/test'
import { copyFileSync, mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, quit } from './app'

test('text undo in the truth table does not reach the fields behind it', async () => {
  const { app, win } = await launch()
  // Auto save writes the edits, so the test works on a copy.
  const file = join(mkdtempSync(join(tmpdir(), 'dn-text-undo-')), 'Mehrheit.dig')
  copyFileSync(resolve(__dirname, '../../docs/demo/Mehrheit.dig'), file)
  await command(app, 'openPath', file)
  const element = await elementIndex(win, 'In', 'A')
  await clickElement(win, element)
  const label = win.locator('#attr-Label')
  await label.fill('')
  await label.pressSequentially('Start')
  await label.press('Enter')
  const labels = (): Promise<string[]> =>
    win.evaluate(() => {
      const s = (window as any).__dnState()
      return s.docs.find((d: any) => d.id === s.activeId).snapshot.elements.map((e: any) => e.label)
    })
  await expect.poll(labels).toContain('Start')

  await command(app, 'truthTable')
  const expression = win.locator('.expr-input input')
  await expression.click()
  await expression.pressSequentially('A B')
  // The first step takes the text back. The others have nothing left to undo.
  for (let i = 0; i < 4; i++) {
    await command(app, 'undo')
    await win.waitForTimeout(100)
  }
  await expect(expression).toHaveValue('')
  await expect(expression).toBeFocused()
  await expect(label).toHaveValue('Start')
  await command(app, 'redo')
  await expect(expression).not.toHaveValue('')

  await win.locator('.analysis').getByRole('button', { name: /^(Close|Schließen)$/ }).click()
  await expect(win.locator('.analysis')).toHaveCount(0)
  await expect(label).toHaveValue('Start')
  expect(await labels()).toContain('Start')
  // Without the table, undo in the field works as before.
  await label.click()
  await command(app, 'undo')
  await expect(label).not.toHaveValue('Start')
  await command(app, 'redo')
  await expect(label).toHaveValue('Start')
  await label.press('End')
  await label.pressSequentially('2')
  await label.press('Enter')
  await expect.poll(labels).toContain('Start2')
  await quit(app)
})
