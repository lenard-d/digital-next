import { expect, test } from '@playwright/test'
import { command, launch, quit } from './app'

test('each output has its K-map, and the text names the sizes that have none', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'tableEditor')
    const sheet = win.locator('.analysis')
    const cells = sheet.locator('td.cell')
    const tab = (n: number) => sheet.locator('header [role="tab"]').nth(n)
    // The first output has two smallest solutions, the second one is 1 everywhere.
    await sheet.locator('.truth').focus()
    for (const v of '11100111') await win.keyboard.press(v)
    await expect(cells).toHaveText([...'11100111'])
    await sheet.getByRole('button', { name: /Add output|Ausgang hinzufügen/ }).click()
    await expect(cells).toHaveCount(16)
    await sheet.locator('th.out').nth(1).getByRole('button', { name: '1', exact: true }).click()
    await expect(cells.nth(7)).toHaveText('1')

    await tab(1).click()
    const outputs = sheet.locator('.kmaps .segmented button')
    const names = await sheet.locator('.expressions .expr .mono:first-child').allInnerTexts()
    await expect(outputs).toHaveText([...new Set(names)])
    await expect(outputs).toHaveCount(2)
    await expect(sheet.locator('.kmap-value', { hasText: '1' })).toHaveCount(6)
    await outputs.nth(1).click()
    await expect(sheet.locator('.kmap-value', { hasText: '1' })).toHaveCount(8)

    for (const inputs of [4, 5]) {
      await tab(0).click()
      await sheet.getByRole('button', { name: /Add input|Eingang hinzufügen/ }).click()
      await expect(cells).toHaveCount(2 ** inputs * 2)
      await tab(1).click()
      await expect(sheet.locator('.kmap')).toHaveCount(inputs === 4 ? 1 : 0)
    }
    await expect(sheet.locator('.analysis-body')).toContainText(/2 (to|bis) 4/)
  } finally {
    await quit(app)
  }
})
