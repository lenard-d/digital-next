import { expect, test, type ElectronApplication, type Page } from '@playwright/test'
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { command, drag, launch, pin, quit } from './app'

/** What happens to text in a property field when the next action starts before Enter. */

type Part = { label: string; x: number; y: number; rot: number }

/** A circuit file with two registers. A is at the top, B is below it. */
function twoParts(name: string): string {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-text-')), `${name}.dig`)
  const register = (label: string, y: number): string =>
    `<visualElement><elementName>Register</elementName><elementAttributes><entry><string>Label</string><string>${label}</string></entry></elementAttributes><pos x="200" y="${y}"/></visualElement>`
  writeFileSync(
    file,
    `<?xml version="1.0" encoding="utf-8"?>
<circuit><version>2</version><attributes/><visualElements>${register('A', 200)}${register('B', 400)}</visualElements><wires/><measurementOrdering/></circuit>`,
  )
  return file
}

/** The parts and the number of wires in the active tab. */
async function circuit(win: Page): Promise<{ parts: Part[]; wires: number }> {
  return win.evaluate(() => {
    type S = { activeId: number; docs: { id: number; snapshot: { elements: Part[]; wires: unknown[] } }[] }
    const s = (window as unknown as { __dnState: () => S }).__dnState()
    const { elements, wires } = s.docs.find((d) => d.id === s.activeId)!.snapshot
    return { parts: elements.map(({ label, x, y, rot }) => ({ label, x, y, rot })), wires: wires.length }
  })
}

const labels = async (win: Page): Promise<string[]> => (await circuit(win)).parts.map((p) => p.label)

/** The middle of the body of a part, which is not near a pin. */
async function middle(win: Page, i: number): Promise<{ x: number; y: number }> {
  const canvas = (await win.locator('.canvas').boundingBox())!
  const p = await win.evaluate((index) => {
    type S = { activeId: number; docs: { id: number; view: { x: number; y: number; scale: number }; snapshot: { elements: { box: number[] }[] } }[] }
    const s = (window as unknown as { __dnState: () => S }).__dnState()
    const d = s.docs.find((x) => x.id === s.activeId)!
    const b = d.snapshot.elements[index].box
    return { x: ((b[0] + b[2]) / 2) * d.view.scale + d.view.x, y: ((b[1] + b[3]) / 2) * d.view.scale + d.view.y }
  }, i)
  return { x: canvas.x + p.x, y: canvas.y + p.y }
}

async function clickPart(win: Page, i: number): Promise<void> {
  const p = await middle(win, i)
  await win.mouse.click(p.x, p.y)
}

/** Selects part A and types a new value without Enter. */
async function typeInA(win: Page, key: string, value: string): Promise<void> {
  await clickPart(win, 0)
  const field = win.locator(`#attr-${key}`)
  await expect(win.locator('#attr-Label')).toHaveValue('A')
  await field.fill(value)
}

for (const [key, value] of [['Label', 'New'], ['Bits', '4']])
  test(`dragging another part moves that part while ${key} has unsent text`, async () => {
    const { app, win } = await launch()
    await command(app, 'openPath', twoParts('Drag'))
    await typeInA(win, key, value)
    const from = await middle(win, 1)
    await drag(win, from, { x: from.x + 100, y: from.y })
    await expect.poll(async () => (await circuit(win)).parts[1].x).toBeGreaterThan(200)
    expect((await circuit(win)).parts[0].x).toBe(200)
    await clickPart(win, 0)
    await expect(win.locator('#attr-Label')).toHaveValue(key === 'Label' ? value : 'A')
    await expect(win.locator(`#attr-${key}`)).toHaveValue(value)
    await quit(app)
  })

test('keys act on the part clicked last, and the text goes to the part before', async () => {
  const { app, win } = await launch()
  const start = async (name: string): Promise<void> => {
    await command(app, 'openPath', twoParts(name))
    await typeInA(win, 'Label', 'New')
    await clickPart(win, 1)
  }

  await start('Delete')
  await win.keyboard.press('Delete')
  await expect.poll(() => labels(win)).toEqual(['New'])

  await start('Cut')
  await win.keyboard.press('ControlOrMeta+x')
  await expect.poll(() => labels(win)).toEqual(['New'])

  await start('Arrow')
  await win.keyboard.press('ArrowRight')
  await expect.poll(async () => (await circuit(win)).parts.map((p) => p.x)).toEqual([200, 220])
  expect(await labels(win)).toEqual(['New', 'B'])

  await start('Rotate')
  await win.keyboard.press('r')
  await expect.poll(async () => (await circuit(win)).parts.map((p) => p.rot)).toEqual([0, 1])
  expect(await labels(win)).toEqual(['New', 'B'])

  // The text was the last change, so undo takes it back and nothing else.
  await start('Undo')
  await win.keyboard.press('ControlOrMeta+z')
  await win.waitForTimeout(300)
  expect(await labels(win)).toEqual(['A', 'B'])
  await quit(app)
})

test('a wire that starts while a field has unsent text is drawn, and the text is kept', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', twoParts('Wire'))
  await typeInA(win, 'Label', 'New')
  const from = await pin(win, 1, 0)
  await drag(win, from, { x: from.x - 80, y: from.y })
  await expect.poll(async () => (await circuit(win)).wires).toBe(1)
  expect(await labels(win)).toEqual(['New', 'B'])
  await quit(app)
})

test('a click on another tab keeps the text in its own circuit', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', twoParts('Other'))
  await clickPart(win, 0)
  await command(app, 'openPath', twoParts('Source'))
  await typeInA(win, 'Label', 'New')
  await win.locator('.tab', { hasText: 'Other' }).click()
  await expect(win.locator('.tab.active')).toContainText('Other')
  await expect(win.locator('#attr-Label')).toHaveValue('A')
  await win.waitForTimeout(300)
  expect(await labels(win)).toEqual(['A', 'B'])
  await win.locator('.tab', { hasText: 'Source' }).click()
  await expect.poll(() => labels(win)).toEqual(['New', 'B'])
  await quit(app)
})

test('Save writes the text that is still in the field', async () => {
  const file = twoParts('Save')
  const { app, win } = await launch()
  await command(app, 'openPath', file)
  await typeInA(win, 'Label', 'New')
  await command(app, 'save')
  expect(readFileSync(file, 'utf8')).toContain('<string>New</string>')
  await quit(app)
})

test('a click on another state keeps the typed name of the state before', async () => {
  const { app, win } = await launch()
  await command(app, 'fsm')
  const states = win.locator('.fsm-state')
  for (const n of [1, 2]) {
    await win.locator('.toolbar .tool').first().click()
    await expect(states).toHaveCount(n)
  }
  await states.nth(0).locator('.fsm-circle').click()
  await win.locator('.fsm-props input').first().fill('Start')
  await states.nth(1).locator('.fsm-circle').click()
  await expect(states.nth(0).locator('.fsm-name')).toHaveText('Start')
  await expect(states.nth(1).locator('.fsm-name')).not.toHaveText('Start')
  await quit(app)
})

/** The core works as usual, but the window gets the answers to `method` only after 1.5 seconds. */
async function delayAnswers(app: ElectronApplication, method: string): Promise<void> {
  await app.evaluate(({ ipcMain }, slow) => {
    type Handler = (e: unknown, method: string, params: unknown) => Promise<unknown>
    const handlers = (ipcMain as unknown as { _invokeHandlers: Map<string, Handler> })._invokeHandlers
    const request = handlers.get('sidecar:request')!
    handlers.set('sidecar:request', async (e, m, params) => {
      const answer = await request(e, m, params)
      if (m === slow) await new Promise((resolve) => setTimeout(resolve, 1500))
      return answer
    })
  }, method)
}

test('text typed for a part that is being deleted does not go to another part', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', twoParts('LateDelete'))
  await clickPart(win, 0)
  await expect(win.locator('#attr-Label')).toHaveValue('A')
  await delayAnswers(app, 'doc.delete')
  await win.keyboard.press('Delete')
  await win.locator('#attr-Label').fill('New')
  await expect.poll(async () => (await circuit(win)).parts.length).toBe(1)
  await expect(win.locator('.toast.error')).toBeVisible()
  expect(await labels(win)).toEqual(['B'])
  await quit(app)
})

test('Cut right after an undo does not delete a part with an old number', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', twoParts('LateRevert'))
  await clickPart(win, 0)
  await win.keyboard.press('Delete')
  await expect.poll(() => labels(win)).toEqual(['B'])
  await clickPart(win, 0)
  await delayAnswers(app, 'doc.revert')
  // The menu command finishes only with the answer, so do not wait for it here.
  const revert = command(app, 'revertToOpened')
  await win.waitForTimeout(300)
  await win.keyboard.press('ControlOrMeta+x')
  await revert
  await expect(win.locator('.toast.error')).toBeVisible()
  expect(await labels(win)).toEqual(['A', 'B'])
  await quit(app)
})

test('text typed after Enter stays when the answer to Enter comes', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', twoParts('LateText'))
  await typeInA(win, 'Label', 'New')
  await delayAnswers(app, 'doc.setAttrs')
  const field = win.locator('#attr-Label')
  await field.press('Enter')
  await field.pressSequentially('er')
  await expect.poll(() => labels(win)).toEqual(['New', 'B'])
  await win.waitForTimeout(300)
  await expect(field).toHaveValue('Newer')
  await field.press('Enter')
  await expect.poll(() => labels(win)).toEqual(['Newer', 'B'])
  await quit(app)
})

test('a field takes no text while its tab closes, so no text is lost', async () => {
  const file = twoParts('CloseText')
  const { app, win } = await launch()
  await command(app, 'openPath', file)
  await typeInA(win, 'Label', 'New')
  await delayAnswers(app, 'doc.setAttrs')
  const closing = command(app, 'closeTab')
  await win.waitForTimeout(300)
  const field = win.locator('#attr-Label')
  await field.focus()
  await win.keyboard.type('er')
  await expect(field).toHaveValue('New')
  await expect(field).not.toBeEditable()
  await closing
  await expect(win.locator('.tab')).toHaveCount(0)
  expect(readFileSync(file, 'utf8')).toContain('<string>New</string>')
  await quit(app)
})

/** A circuit file with one ROM. */
function rom(): string {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-text-')), 'Rom.dig')
  writeFileSync(
    file,
    `<?xml version="1.0" encoding="utf-8"?>
<circuit><version>2</version><attributes/><visualElements><visualElement><elementName>ROM</elementName><elementAttributes/><pos x="200" y="200"/></visualElement></visualElements><wires/><measurementOrdering/></circuit>`,
  )
  return file
}

test('ROM data with a bad character shows a message when the user clicks elsewhere', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', rom())
  await clickPart(win, 0)
  await win.locator('#attr-Data').fill('0x12')
  const part = await middle(win, 0)
  await win.mouse.click(part.x + 200, part.y + 150)
  await expect(win.locator('.toast.error')).toHaveText(/Invalid text in a field|Ungültiger Text in einem Feld/)
  await quit(app)
})

test('a tab with refused text asks before it closes', async () => {
  const { app, win } = await launch()
  // Click a button by its text, so the test fails if the question does not have it.
  await app.evaluate(({ dialog }) => {
    const answers = [/^(Keep Editing|Weiter bearbeiten)$/, /^(Close Without the Text|Ohne den Text schließen)$/]
    dialog.showMessageBox = (async (_win: unknown, { buttons }: { buttons: string[] }) => {
      const answer = answers.shift()!
      return { response: buttons.length === 2 ? buttons.findIndex((b) => answer.test(b)) : -1, checkboxChecked: false }
    }) as unknown as typeof dialog.showMessageBox
  })
  await command(app, 'openPath', rom())
  await clickPart(win, 0)
  const data = win.locator('#attr-Data')
  await data.fill('not hex')
  await command(app, 'closeTab')
  await expect(win.locator('.tab')).toHaveCount(1)
  await expect(data).toHaveValue('not hex')
  await command(app, 'closeTab')
  await expect(win.locator('.tab')).toHaveCount(0)
  await quit(app)
})
