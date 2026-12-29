import { expect, test } from '@playwright/test'
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { clickElement, command, launch, quit } from './app'

/** Odd and above 2^53, so a JavaScript number cannot hold it. */
const VALUE = '9007199254740993'

test('a typed 64-bit constant keeps every bit', async () => {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-inspector-')), 'Const.dig')
  writeFileSync(
    file,
    `<?xml version="1.0" encoding="utf-8"?>
<circuit><version>2</version><attributes/><visualElements><visualElement><elementName>Const</elementName>
<elementAttributes><entry><string>Bits</string><int>64</int></entry></elementAttributes><pos x="200" y="200"/>
</visualElement></visualElements><wires/><measurementOrdering/></circuit>`,
  )
  const { app, win } = await launch()
  await command(app, 'openPath', file)
  await command(app, 'selectAll')
  const field = win.locator('#attr-Value')
  await field.fill(VALUE)
  await field.press('Enter')
  await command(app, 'save')
  expect(readFileSync(file, 'utf8')).toContain(`<long>${VALUE}</long>`)
  await expect(field).toHaveValue(VALUE)
  await quit(app)
})

test('a refused value does not appear on the next part', async () => {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-inspector-')), 'Two.dig')
  const constant = (y: number): string =>
    `<visualElement><elementName>Const</elementName><elementAttributes/><pos x="200" y="${y}"/></visualElement>`
  writeFileSync(
    file,
    `<?xml version="1.0" encoding="utf-8"?>
<circuit><version>2</version><attributes/><visualElements>${constant(200)}${constant(300)}</visualElements><wires/><measurementOrdering/></circuit>`,
  )
  const { app, win } = await launch()
  await command(app, 'openPath', file)
  const field = win.locator('#attr-Value')
  await clickElement(win, 0)
  await field.fill('abc')
  await field.press('Enter')
  await expect(win.locator('.toast.error')).toBeVisible()
  await clickElement(win, 1)
  await expect(win.locator('.inspector h2')).toBeVisible()
  await expect(field).toHaveValue('1')
  await quit(app)
})
