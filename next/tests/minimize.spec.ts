import { expect, test, type ElectronApplication, type Page } from '@playwright/test'
import { command, launch, quit } from './app'

const view = (win: Page) => win.locator('.minimize')
const step = (win: Page, n: number) => view(win).getByRole('tab').nth(n)
const cells = (win: Page) => win.locator('.analysis td.cell')

/** Opens a new table with 4 inputs, types the first output and shows the minimization table. */
async function open(app: ElectronApplication, win: Page, values: string): Promise<void> {
  await command(app, 'tableEditor')
  await win.getByRole('button', { name: /Add input|Eingang hinzufügen/ }).click()
  await expect(cells(win)).toHaveCount(16)
  await win.locator('.truth').focus()
  for (const v of values) await win.keyboard.press(v)
  await expect(cells(win)).toHaveText([...values])
  await showTab(win, /^(Minimize|Minimieren)$/)
}

const showTab = (win: Page, name: RegExp): Promise<void> => win.locator('.analysis header').getByRole('tab', { name }).click()

test('the way to the smallest expression, step by step', async () => {
  const { app, win } = await launch()
  try {
    // Ones at 4, 8, 10, 11, 12, 15 and x at 9, 14, calculated by hand.
    await open(app, win, '000010001x1110x1')
    await expect(view(win).locator('tbody')).toHaveCount(4)
    await expect(view(win).locator('tbody').nth(1).locator('td.first-out')).toHaveText(['x', '1', '1'])

    await step(win, 0).focus()
    await win.keyboard.press('ArrowRight')
    await expect(step(win, 1)).toBeFocused()
    await expect(view(win).locator('table')).toHaveCount(3)
    await expect(view(win).locator('.mark strong')).toHaveText(['P1', 'P2', 'P3', 'P4'])
    await win.screenshot({ path: 'test-results/minimize-combine.png' })

    await win.keyboard.press('ArrowRight')
    await expect(view(win).locator('tbody tr td:last-child')).toHaveText(['4, 12', '8, (9), 10, 11', '8, 10, 12, (14)', '10, 11, (14), 15'])

    await win.keyboard.press('ArrowRight')
    await expect(view(win).locator('tr.essential th')).toHaveText(['P1', 'P4'])
    await expect(view(win).locator('.alone')).toHaveCount(2)
    await expect(view(win).locator('tfoot td').nth(1)).toBeEmpty() // row 8 is still open
    await win.screenshot({ path: 'test-results/minimize-cover.png' })

    // The first solution is the one in the list of expressions, and there is one more.
    await win.keyboard.press('ArrowRight')
    const result = view(win).locator('.minimize-result')
    const first = await win.locator('.expressions .expr').first().innerText()
    await expect(result).toHaveText(first)
    await expect(view(win).getByRole('status')).toHaveText(/1 (of|von) 2/)
    await view(win).getByRole('button', { name: /Next|Nächste/ }).click()
    await expect(result).not.toHaveText(first)

    // A look at the K-map keeps the step. An undo of the last row changes the result.
    await showTab(win, /K-Map|KV/)
    await showTab(win, /^(Minimize|Minimieren)$/)
    await expect(step(win, 4)).toHaveAttribute('aria-selected', 'true')
    await command(app, 'undo')
    await expect(result).not.toHaveText(first)
    await expect(result).toHaveText(await win.locator('.expressions .expr').first().innerText())
    await win.keyboard.press('Escape')
  } finally {
    await quit(app)
  }
})

test('the minimization table for other outputs, constants and large tables', async () => {
  const { app, win } = await launch()
  try {
    await open(app, win, '0000000000000000')
    const result = view(win).locator('.minimize-result')
    await expect(result).toHaveText(/= 0$/)
    await expect(view(win).getByRole('tab')).toHaveCount(0)

    await showTab(win, /^(Table|Tabelle)$/)
    await win.getByRole('button', { name: /Add output|Ausgang hinzufügen/ }).click()
    await expect(cells(win)).toHaveCount(32)
    await win.locator('.analysis th.out').nth(1).getByRole('button', { name: '1', exact: true }).click()
    await expect(cells(win).nth(1)).toHaveText('1')
    await showTab(win, /^(Minimize|Minimieren)$/)
    await expect(result).toHaveText(/= 0$/)
    await view(win).locator('.segmented button').nth(1).click()
    await expect(result).toHaveText(/= 1$/)

    await showTab(win, /^(Table|Tabelle)$/)
    await win.getByRole('button', { name: /Add input|Eingang hinzufügen/ }).click()
    await expect(cells(win)).toHaveCount(64)
    await showTab(win, /^(Minimize|Minimieren)$/)
    await expect(view(win)).toHaveCount(0)
    await expect(win.locator('.analysis-body')).toContainText(/from 5 inputs on|Ab 5 Eingängen/)
  } finally {
    await quit(app)
  }
})
