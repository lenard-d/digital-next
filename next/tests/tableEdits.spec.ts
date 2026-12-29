import { expect, test } from '@playwright/test'
import { command, launch, quit } from './app'

test('edit all outputs, undo and redo in the table, then recover a removed input', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'tableEditor')
    const sheet = win.locator('.analysis')
    const grid = sheet.locator('.truth')
    const cells = grid.locator('td.cell')
    const edit = sheet.getByRole('button', { name: /^(Edit|Bearbeiten)$/ })
    const menu = sheet.getByRole('group', { name: /^(Edit|Bearbeiten)$/ })
    await grid.focus()
    for (const v of ['1', 'x', '0', '1']) await win.keyboard.press(v)
    const original = ['1', 'x', '0', '1', '0', '0', '0', '0']
    await expect(cells).toHaveText(original)
    await edit.press('Enter')
    await expect(menu).toBeVisible()
    await win.keyboard.press('Escape')
    await expect(menu).toBeHidden()
    await edit.click()
    await menu.getByRole('button', { name: /Swap|vertauschen/ }).click()
    await expect(cells).toHaveText(['0', 'x', '1', '0', '1', '1', '1', '1'])
    await edit.click()
    await menu.getByRole('button', { name: /Replace x with 1|x durch 1/ }).click()
    await expect(cells.nth(1)).toHaveText('1')
    await win.keyboard.press('ControlOrMeta+z')
    await expect(cells.nth(1)).toHaveText('x')
    await command(app, 'redo')
    await expect(cells.nth(1)).toHaveText('1')
    await command(app, 'undo')
    await command(app, 'undo')
    await expect(cells).toHaveText(original)
    await sheet.getByRole('button', { name: /Remove last input|Eingang entfernen/ }).click()
    await expect(cells).toHaveCount(4)
    await edit.click()
    await menu.getByRole('button', { name: /Undo|Widerrufen/ }).click()
    await expect(cells).toHaveText(original)
  } finally {
    await quit(app)
  }
})
