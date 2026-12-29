import { expect, test, type Page } from '@playwright/test'
import { command, launch, quit } from './app'

/** Names of the parts in the active circuit, without inputs and outputs. */
const gates = (win: Page): Promise<string[]> =>
  win.evaluate(() => {
    type S = { activeId: number; docs: { id: number; snapshot: { elements: { name: string }[] } }[] }
    const s = (window as unknown as { __dnState: () => S }).__dnState()
    const names = s.docs.find((d) => d.id === s.activeId)?.snapshot.elements.map((e) => e.name) ?? []
    return [...new Set(names)].filter((n) => n !== 'In' && n !== 'Out').sort()
  })

test('the table stays open after a circuit is created, with its x values', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'tableEditor')
    const sheet = win.locator('.sheet.analysis')
    const cells = sheet.locator('td.cell')
    const created = sheet.getByRole('status')
    const values = ['1', 'x', '0', '1', 'x', 'x', '0', '0']
    await sheet.locator('.truth').focus()
    for (const v of values) await win.keyboard.press(v)
    await expect(cells).toHaveText(values)
    await expect(created).toBeEmpty()

    await sheet.locator('.create-row .primary').click()
    await expect(win.locator('.tab')).toHaveCount(1)
    await expect(created).toHaveText(/new tab|neuen Tab/)
    await expect(cells).toHaveText(values)
    await win.screenshot({ path: 'test-results/table-stays.png' })

    await sheet.locator('.create-row button', { hasText: /^(NAND only|Nur NAND)$/ }).click()
    await expect(win.locator('.tab')).toHaveCount(2)
    expect(await gates(win)).toEqual(['NAnd'])
    await expect(created).toHaveText(/new tab|neuen Tab/)

    // The line is about the table as it was. After an edit it goes away.
    await cells.first().click()
    await expect(cells.first()).toHaveText('x')
    await expect(created).toBeEmpty()

    // The table takes a circuit from an expression as calmly, without a question.
    await sheet.locator('.expr-input input').fill('A B')
    await sheet.locator('.expr-input input').press('Enter')
    await expect(win.locator('.tab')).toHaveCount(3)
    await expect(cells.first()).toHaveText('x')
    expect(await gates(win)).toEqual(['And'])
  } finally {
    await quit(app)
  }
})
