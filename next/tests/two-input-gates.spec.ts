import { expect, test } from '@playwright/test'
import { command, launch, quit } from './app'

test('truth table: create a circuit from one kind of gate with two inputs', async () => {
  const { app, win } = await launch()
  await command(app, 'tableEditor')
  // Y = 1 only for A = B = C = 0: three inverters, and one gate with three inputs without the limit
  await win.locator('.analysis tbody tr').nth(0).locator('td.cell').click()
  await expect(win.locator('.analysis .expr')).toContainText('∧')
  await win.screenshot({ path: 'test-results/two-input-gates.png' })
  await win.locator('.analysis .create-row button', { hasText: /NAND.*2|NAND.*two/ }).click()
  await expect(win.locator('.analysis')).toHaveCount(0)
  const names = await win.evaluate(() => {
    type S = { activeId: number; docs: { id: number; snapshot: { elements: { name: string }[] } }[] }
    const s = (window as unknown as { __dnState: () => S }).__dnState()
    return s.docs.find((d) => d.id === s.activeId)!.snapshot.elements.map((e) => e.name)
  })
  expect(names.filter((n) => n !== 'In' && n !== 'Out')).toEqual(Array(7).fill('NAnd'))
  await win.screenshot({ path: 'test-results/two-input-circuit.png' })
  await quit(app)
})
