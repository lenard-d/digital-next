import { expect, test } from '@playwright/test'
import { command, launch, quit } from './app'

type Doc = { id: number; snapshot: { elements: { name: string; label?: string }[] } }

test('a circuit from the suggested equation has Y only as the output', async () => {
  const { app, win } = await launch()
  await command(app, 'expression')
  const input = win.locator('.expr-input input')
  const error = win.locator('.analysis-error')

  // not clear: no circuit, and the typed text stays
  await input.fill('S = A ^ B C = A B')
  await input.press('Enter')
  await expect(error).toContainText('Y = (A = B)')
  await expect(input).toHaveValue('S = A ^ B C = A B')
  await expect(win.locator('.tab')).toHaveCount(0)

  await input.fill((await input.getAttribute('placeholder'))!)
  await input.press('Enter')
  await expect(win.locator('.tab')).toHaveCount(1)
  const labels = await win.evaluate(() => {
    const s = (window as unknown as { __dnState: () => { activeId: number; docs: Doc[] } }).__dnState()
    const all = s.docs.find((d) => d.id === s.activeId)!.snapshot.elements
    return ['In', 'Out'].map((name) => all.filter((e) => e.name === name).map((e) => e.label).sort())
  })
  expect(labels).toEqual([['A', 'B', 'C'], ['Y']])
  await quit(app)
})
