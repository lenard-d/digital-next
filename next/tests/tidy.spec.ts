import { expect, test } from '@playwright/test'
import { mkdtempSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { clickElement, command, launch, pin, quit } from './app'

/** An input and an output that are one grid step apart. */
function crooked(): string {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-tidy-')), 'Offset.dig')
  writeFileSync(file, `<circuit><version>2</version><attributes/><visualElements>
    <visualElement><elementName>In</elementName><elementAttributes/><pos x="0" y="0"/></visualElement>
    <visualElement><elementName>Out</elementName><elementAttributes/><pos x="200" y="20"/></visualElement>
  </visualElements><wires><wire><p1 x="0" y="0"/><p2 x="200" y="20"/></wire></wires></circuit>`)
  return file
}

test('tidy aligns connected parts and undo restores the old wire', async () => {
  const file = crooked()
  const { app, win } = await launch()
  try {
    await command(app, 'autoSave')
    await command(app, 'openPath', file)
    const start = await pin(win, 0, 0)
    const end = await pin(win, 1, 0)
    expect(end.y).toBeGreaterThan(start.y)
    await win.screenshot({ path: 'test-results/tidy-before.png' })
    await win.getByRole('button', { name: /^(Tidy|Aufräumen)$/ }).click()
    await expect.poll(async () => (await pin(win, 1, 0)).y).toBe(start.y)
    for (const theme of ['light', 'dark'] as const) {
      await app.evaluate(({ nativeTheme }, value) => { nativeTheme.themeSource = value }, theme)
      await win.screenshot({ path: `test-results/tidy-${theme}.png` })
    }
    await command(app, 'tidy')
    await expect(win.locator('.toast')).toBeVisible()
    await command(app, 'undo')
    expect(await pin(win, 1, 0)).toEqual(end)
    await expect(win.locator('.tab.active')).not.toHaveClass(/modified/)
  } finally {
    await quit(app)
  }
})

test('tidy works directly after text was typed', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', crooked())
    await clickElement(win, 0)
    await win.locator('#attr-Label').fill('New')
    await win.getByRole('button', { name: /^(Tidy|Aufräumen)$/ }).click()
    await expect.poll(async () => (await pin(win, 1, 0)).y).toBe((await pin(win, 0, 0)).y)
    await expect(win.locator('#attr-Label')).toHaveValue('New')
  } finally {
    await quit(app)
  }
})
