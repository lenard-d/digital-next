import { expect, test } from '@playwright/test'
import { copyFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, pin, quit } from './app'

test('read a changing wire with the mouse and keyboard', async ({}, info) => {
  const { app, win } = await launch()
  try {
    const file = info.outputPath('Mehrheit.dig')
    await copyFile(resolve(__dirname, '../../docs/demo/Mehrheit.dig'), file)
    await command(app, 'openPath', file)
    await command(app, 'simStart')
    const index = await elementIndex(win, 'In', 'A')
    const input = await pin(win, index, 0)
    const reading = win.locator('.wire-reading')
    await win.mouse.move(input.x, input.y + 24)
    await expect(reading.locator('strong')).toContainText('A')
    await expect(reading.locator('dd')).toHaveText(['0x0', '0', '0'])
    await command(app, 'save')
    await expect(reading.locator('dd')).toHaveText(['0x0', '0', '0'])
    await clickElement(win, index)
    await win.mouse.move(input.x, input.y + 24)
    await expect(reading.locator('dd')).toHaveText(['0x1', '1', '-1'])
    await win.mouse.move(0, 0)
    await expect(reading).toHaveCount(0)
    const probe = win.locator('.wire-probe')
    await probe.focus()
    await expect(reading).toBeVisible()
    await probe.press('ArrowRight')
    await expect(probe).toHaveAttribute('aria-valuenow', '2')
    // the mouse wins again as soon as it moves
    await win.mouse.move(input.x, input.y + 24)
    await expect(reading.locator('strong')).toHaveText('A · 1 bit')
    await command(app, 'simStop')
    await expect(reading).toHaveCount(0)
  } finally {
    await quit(app)
  }
})
