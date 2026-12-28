import { expect, test } from '@playwright/test'
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { command, drag, launch, quit } from './app'

test('notes move independently of their arrow and leave the circuit alone', async () => {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-notes-')), 'Signal.dig')
  const xml = `<circuit><version>2</version><attributes/><visualElements>
    <visualElement><elementName>In</elementName><elementAttributes/><pos x="0" y="0"/></visualElement>
    <visualElement><elementName>Out</elementName><elementAttributes/><pos x="200" y="0"/></visualElement>
  </visualElements><wires><wire><p1 x="0" y="0"/><p2 x="200" y="0"/></wire></wires></circuit>`
  writeFileSync(file, xml)
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', file)
    const button = (name: RegExp) => win.getByRole('button', { name })
    const editor = win.getByRole('dialog')
    await win.screenshot({ path: 'test-results/notes-before.png' })
    const add = button(/^(Add note|Notiz hinzufügen)$/)
    await expect(add).toBeEnabled()
    await add.press('Enter')
    await editor.getByRole('textbox').fill('Enable signal')
    const blocked = editor.getByRole('alert').filter({ hasText: /Apply or cancel the note first|Erst die Notiz/ })
    await expect(blocked).toHaveCount(0)
    await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].close())
    await expect(blocked).toBeVisible()
    await expect(editor.getByRole('textbox')).toHaveValue('Enable signal')
    await win.screenshot({ path: 'test-results/notes-blocked.png' })
    for (const id of ['simStart', 'presentation', 'nextTab', 'closeTab']) {
      await command(app, id)
      await expect(editor.getByRole('textbox')).toHaveValue('Enable signal')
      await expect(editor.getByRole('button', { name: /Cancel|Abbrechen/ })).toBeEnabled()
    }
    await editor.getByRole('checkbox').check()
    await editor.getByRole('button', { name: /Apply|Übernehmen/ }).click()
    const label = button(/^Enable signal$/)
    await expect(label).toBeVisible()
    const tip = button(/^(Arrow target|Pfeilziel) Enable signal$/)
    const target = await tip.boundingBox()
    const start = (await label.boundingBox())!
    await drag(win, { x: start.x + 8, y: start.y + 8 }, { x: start.x - 100, y: start.y + 40 })
    await expect(label).toBeEnabled()
    await expect.poll(async () => (await label.boundingBox())!.x).toBeLessThan(start.x - 90)
    expect(await tip.boundingBox()).toEqual(target)
    for (const theme of ['light', 'dark'] as const) {
      await app.evaluate(({ nativeTheme }, value) => { nativeTheme.themeSource = value }, theme)
      await win.screenshot({ path: `test-results/notes-${theme}.png` })
    }
    await label.click()
    await editor.getByRole('textbox').fill('Copy of signal')
    await editor.getByRole('button', { name: /Copy|Kopieren/ }).click()
    const copy = button(/^Copy of signal$/)
    await copy.click()
    await editor.getByRole('button', { name: /Delete|Löschen/ }).click()
    await expect(editor).toHaveCount(0)
    await expect(copy).toHaveCount(0)
    await command(app, 'undo')
    await expect(copy).toBeVisible()
    await expect.poll(() => readFileSync(file, 'utf8')).toContain('Copy of signal')
    await command(app, 'closeTab')
    await command(app, 'openPath', file)
    await expect(copy).toBeVisible()
    await expect(label).toBeVisible()
  } finally {
    await quit(app)
  }
})
