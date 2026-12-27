import { expect, test, type ElectronApplication, type Page } from '@playwright/test'
import { copyFileSync, existsSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, quit } from './app'

const EXAMPLE = resolve(__dirname, '../../src/main/dig/nmos/inverterNmos.dig')
const tempFolder = (): string => mkdtempSync(join(tmpdir(), 'dn-tables-'))

const sheet = (win: Page) => win.locator('.analysis')
const firstCell = (win: Page) => win.locator('.analysis tbody td.cell').first()

/** Opens a new table and changes its first output to 1. */
async function editNewTable(app: ElectronApplication, win: Page): Promise<void> {
  await command(app, 'tableEditor')
  await firstCell(win).click()
  await expect(firstCell(win)).toHaveText('1')
}

/** Answers the unsaved changes question without a dialog. Returns how often it came. */
async function answer(app: ElectronApplication, button: 'save' | 'cancel' | 'discard', savePath = ''): Promise<() => Promise<number>> {
  await app.evaluate(
    ({ dialog }, [response, filePath]) => {
      const asked = { count: 0 }
      Object.assign(globalThis, { asked })
      dialog.showMessageBox = async () => {
        asked.count++
        return { response, checkboxChecked: false }
      }
      dialog.showSaveDialog = async () => ({ canceled: !filePath, filePath })
    },
    [['save', 'cancel', 'discard'].indexOf(button), savePath] as const,
  )
  return () => app.evaluate(() => (globalThis as unknown as { asked: { count: number } }).asked.count)
}

test('auto save of the circuit keeps an edited truth table', async () => {
  const file = join(tempFolder(), 'Inverter.dig')
  copyFileSync(EXAMPLE, file)
  const original = readFileSync(file, 'utf8')
  const { app, win } = await launch({ DN_AUTO_SAVE_DELAY_MS: '600000' })
  await command(app, 'openPath', file)
  await command(app, 'selectAll')
  await command(app, 'rotate')
  await editNewTable(app, win)

  // The window loses the focus, so auto save writes the circuit.
  await win.evaluate(() => window.dispatchEvent(new Event('blur')))
  await expect.poll(() => readFileSync(file, 'utf8')).not.toBe(original)
  await expect(win.locator('.tab.active')).not.toHaveClass(/modified/)
  await win.waitForTimeout(300)
  await expect(firstCell(win)).toHaveText('1')
  await quit(app)
})

test('an edited truth table asks before it closes', async () => {
  const { app, win } = await launch()
  await editNewTable(app, win)

  // Cancel keeps the table, however it was about to close.
  const asked = await answer(app, 'cancel')
  await win.keyboard.press('Escape')
  await expect.poll(asked).toBe(1)
  await command(app, 'tableEditor')
  await expect.poll(asked).toBe(2)
  await command(app, 'closeTab') // closes the window, because no tab is open
  await expect.poll(asked).toBe(3)
  await expect(firstCell(win)).toHaveText('1')

  // Save writes the table and closes the sheet.
  const path = join(tempFolder(), 'Table.tru')
  await answer(app, 'save', path)
  await win.keyboard.press('Escape')
  await expect(sheet(win)).toHaveCount(0)
  expect(existsSync(path)).toBe(true)

  // An unchanged table closes without a question.
  const askedAgain = await answer(app, 'cancel')
  await command(app, 'openPath', path)
  await expect(firstCell(win)).toHaveText('1')
  await sheet(win).locator('header .icon-button').click()
  await expect(sheet(win)).toHaveCount(0)
  expect(await askedAgain()).toBe(0)
  await quit(app)
})

test('an unedited table of a circuit follows an undo, an edited one does not', async () => {
  const file = join(tempFolder(), 'Wire.dig')
  const part = (name: string, label: string, x: number): string =>
    `<visualElement><elementName>${name}</elementName><elementAttributes><entry><string>Label</string><string>${label}</string></entry></elementAttributes><pos x="${x}" y="200"/></visualElement>`
  writeFileSync(
    file,
    `<?xml version="1.0" encoding="utf-8"?>
<circuit><version>2</version><attributes/><visualElements>${part('In', 'A', 200)}${part('Out', 'Y', 400)}</visualElements>
<wires><wire><p1 x="200" y="200"/><p2 x="400" y="200"/></wire></wires><measurementOrdering/></circuit>`,
  )
  const { app, win } = await launch({ DN_AUTO_SAVE_DELAY_MS: '600000' })
  await command(app, 'openPath', file)
  await clickElement(win, await elementIndex(win, 'In', 'A'))
  const label = win.locator('#attr-Label')
  await label.fill('B')
  await label.press('Enter')
  await label.blur() // in a text field, undo changes only the text
  await expect.poll(() => elementIndex(win, 'In', 'B')).toBeGreaterThanOrEqual(0)

  const input = win.locator('.analysis th.in .col-name')
  await command(app, 'truthTable')
  await expect(input).toHaveText('B')
  await command(app, 'undo')
  await expect.poll(() => elementIndex(win, 'In', 'A')).toBeGreaterThanOrEqual(0)
  await expect(input).toHaveText('A')

  await firstCell(win).click()
  await expect(firstCell(win)).toHaveText('1')
  await command(app, 'redo')
  await expect.poll(() => elementIndex(win, 'In', 'B')).toBeGreaterThanOrEqual(0)
  await win.waitForTimeout(300)
  await expect(input).toHaveText('A')
  await expect(firstCell(win)).toHaveText('1')
  await quit(app)
})
