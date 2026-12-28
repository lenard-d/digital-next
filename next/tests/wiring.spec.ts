import { expect, test } from '@playwright/test'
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
