import { expect, test } from '@playwright/test'
import { mkdtempSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, quit } from './app'

test('trace a live wire by click and keyboard without toggling an input', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', resolve(__dirname, '../../docs/demo/Mehrheit.dig'))
    await command(app, 'simStart')
    await expect(win.locator('.simbar')).toBeVisible()
    await clickElement(win, await elementIndex(win, 'In', 'A'))
    const high = win.locator('.wires [style*="wire-high"]')
    await expect.poll(() => high.count()).toBeGreaterThan(0)
    const before = await high.count()
    const line = await win.locator('.wires > g').first().boundingBox()
    if (!line) throw new Error('Wire is not visible')
    await win.mouse.click(line.x + line.width / 2, line.y + line.height / 2)
    const panel = win.locator('.wire-trace')
    await expect(panel.getByRole('list')).toContainText('In A')
    await expect(win.locator('.selection rect')).toHaveCount(1)
    await expect(high).toHaveCount(before)
    await panel.getByRole('spinbutton').press('Escape')
    await expect(win.locator('.selection rect')).toHaveCount(0)
    await panel.getByRole('spinbutton').fill('7')
    await expect(win.locator('.selection line')).toHaveCount(1)
    await panel.getByRole('spinbutton').press('Enter')
    await expect(panel.getByRole('list')).toContainText('Or')
    await expect(high).toHaveCount(before)
    for (const theme of ['light', 'dark'] as const) {
      await app.evaluate(({ nativeTheme }, value) => { nativeTheme.themeSource = value }, theme)
      await win.screenshot({ path: `test-results/trace-${theme}.png` })
    }
    await expect(panel.getByRole('listitem').first()).toContainText('= 0')
    await clickElement(win, await elementIndex(win, 'In', 'B'))
    await clickElement(win, await elementIndex(win, 'In', 'C'))
    await expect(panel.getByRole('listitem').first()).toContainText('= 1')
    await win.setViewportSize({ width: 900, height: 640 })
    const bounds = (await panel.boundingBox())!
    const canvas = (await win.locator('.canvas').boundingBox())!
    expect(bounds.height).toBeLessThan(canvas.height * 0.35)
    await command(app, 'simStop')
    await expect(panel).toHaveCount(0)
  } finally {
    await quit(app)
  }
})

for (const hertz of [5, 100]) test(`trace a wire while a clock runs at ${hertz} Hz`, async () => {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-trace-')), 'clock.dig')
  const entry = (key: string, value: string) => `<entry><string>${key}</string>${value}</entry>`
  const clock = entry('runRealTime', '<boolean>true</boolean>') + entry('Frequency', `<int>${hertz}</int>`)
  writeFileSync(file, `<circuit><version>2</version><attributes/><visualElements>
    <visualElement><elementName>Clock</elementName><elementAttributes>${clock}</elementAttributes><pos x="0" y="0"/></visualElement>
    <visualElement><elementName>Out</elementName><elementAttributes/><pos x="200" y="0"/></visualElement>
  </visualElements><wires><wire><p1 x="0" y="0"/><p2 x="200" y="0"/></wire></wires></circuit>`)
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', file)
    await command(app, 'simStart')
    const panel = win.locator('.wire-trace')
    await panel.getByRole('spinbutton').press('Enter')
    await expect(panel.getByRole('status')).toContainText(/too fast|zu schnell/, { timeout: 3000 })
    await expect(panel.getByRole('listitem').first()).toBeVisible()
    // The list and the message stay. Before, they were hidden by each new frame.
    const missing = await win.evaluate(async () => {
      let count = 0
      for (let i = 0; i < 40; i++) {
        await new Promise((done) => setTimeout(done, 50))
        if (!document.querySelector('.wire-trace li') || !document.querySelector('.wire-trace [role=status]')) count++
      }
      return count
    })
    expect(missing).toBe(0)
    // No marks of an older moment. The line is only the preview of the focused number field.
    await expect(win.locator('.selection rect')).toHaveCount(0)
    if (hertz === 100) await win.screenshot({ path: 'test-results/trace-fast.png' })
  } finally {
    await quit(app)
  }
})

test('Escape on a button of the trace panel closes the trace and keeps the simulation', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', resolve(__dirname, '../../docs/demo/Mehrheit.dig'))
    await command(app, 'simStart')
    const panel = win.locator('.wire-trace')
    await panel.getByRole('spinbutton').press('Enter')
    await expect(panel.getByRole('list')).toBeVisible()
    await panel.getByRole('button').first().press('Escape')
    await expect(panel.getByRole('list')).toHaveCount(0)
    // A stop would be drawn when the next command is done.
    await command(app, 'fit')
    await expect(win.locator('.simbar')).toBeVisible()
  } finally {
    await quit(app)
  }
})
