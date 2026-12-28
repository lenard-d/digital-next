import { expect, test } from '@playwright/test'
import { mkdtempSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { command, drag, launch, pin, quit } from './app'

test('navigate open inputs and repair the connection', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'new')
    const box = (await win.locator('.canvas').boundingBox())!
    for (const [query, x] of [['In', 120], ['And', 340]] as const) {
      await win.locator('#dn-palette-search').fill(query)
      await win.locator('.palette-item').first().click()
      await win.mouse.click(box.x + x, box.y + 200)
    }
    const marks = win.locator('.wiring-marks circle')
    await expect(marks).toHaveCount(2)
    const counter = win.locator('.wiring-note button')
    await counter.press('Enter')
    const message = win.locator('.wiring-note [role=status]')
    await expect(message).not.toBeEmpty()
    const first = await message.innerText()
    await counter.press('Space')
    await expect(message).not.toHaveText(first)
    await drag(win, await pin(win, 0, 0), await pin(win, 1, 0))
    await expect(marks).toHaveCount(1)
    await command(app, 'undo')
    await expect(marks).toHaveCount(2)
  } finally {
    await quit(app)
  }
})

test('auto save keeps the marks and the open explanation', async () => {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-wiring-')), 'open.dig')
  const and = '<visualElement><elementName>And</elementName><elementAttributes/><pos x="200" y="200"/></visualElement>'
  writeFileSync(file, `<?xml version="1.0" encoding="utf-8"?><circuit><version>2</version><attributes/><visualElements>${and}</visualElements><wires/></circuit>`)
  // The save comes long after the marks (550 ms), so the test sees both states.
  const { app, win } = await launch({ DN_AUTO_SAVE_DELAY_MS: '3000' })
  try {
    await command(app, 'openPath', file)
    const tab = win.locator('.tab.active')
    await command(app, 'selectAll')
    await command(app, 'rotate')
    await expect(tab).toHaveClass(/modified/)
    const marks = win.locator('.wiring-marks circle')
    await expect(marks).toHaveCount(2)
    await win.locator('.wiring-note button').click()
    const message = win.locator('.wiring-note [role=status]')
    const text = await message.innerText()
    expect(text).not.toBe('')
    // The marks must not go away for a moment either.
    await win.evaluate(() => {
      const w = window as unknown as { __lost: boolean }
      w.__lost = false
      new MutationObserver(() => { if (!document.querySelector('.wiring-marks circle')) w.__lost = true })
        .observe(document.body, { childList: true, subtree: true })
    })
    await expect(tab).toHaveClass(/modified/)
    await expect(tab).not.toHaveClass(/modified/, { timeout: 8000 })
    await win.waitForTimeout(800)
    expect(await win.evaluate(() => (window as unknown as { __lost: boolean }).__lost)).toBe(false)
    await expect(message).toHaveText(text)
    await command(app, 'undo')
    await expect(marks).toHaveCount(2)
  } finally {
    await quit(app)
  }
})
