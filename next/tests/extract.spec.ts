import { expect, test, type ElectronApplication, type Page } from '@playwright/test'
import { copyFileSync, cpSync, existsSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, quit } from './app'

test('extract four gates, undo in one step and keep the new file', async () => {
  const folder = mkdtempSync(resolve(tmpdir(), 'dn-extract-'))
  const file = resolve(folder, 'Majority.dig')
  const child = resolve(folder, 'Vote.dig')
  copyFileSync(resolve(__dirname, '../../docs/demo/Mehrheit.dig'), file)
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', file)
    await command(app, 'selectAll')
    await command(app, 'commandPalette')
    const palette = win.locator('.command-palette')
    const action = palette.getByRole('option', { name: /Create subcircuit from selection|Auswahl zur Unterschaltung/ })
    await action.click()
    const input = win.locator('#dn-prompt')
    await input.fill('Vote')
    await input.press('Enter')
    await expect.poll(() => elementIndex(win, 'Vote.dig')).toBeGreaterThanOrEqual(0)
    await expect(win.getByText(/Kept in the parent|In der Hauptschaltung geblieben/)).toBeVisible()
    expect(await elementIndex(win, 'And')).toBe(-1)
    expect(existsSync(child)).toBe(true)
    const saved = readFileSync(child, 'utf8')
    await command(app, 'undo')
    expect(await elementIndex(win, 'And')).toBe(2)
    expect(await elementIndex(win, 'Vote.dig')).toBe(-1)
    expect(readFileSync(child, 'utf8')).toBe(saved)
  } finally {
    await quit(app)
  }
})

test('extract a multiplexer and ROM reader but keep the bus driver in the processor', async () => {
  const folder = mkdtempSync(resolve(tmpdir(), 'dn-processor-'))
  cpSync(resolve(__dirname, '../../src/main/dig/processor'), folder, { recursive: true })
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', resolve(folder, 'Processor.dig'))
    await clickElement(win, 2)
    await command(app, 'extract')
    const input = win.locator('#dn-prompt')
    await input.fill('Mux')
    await input.press('Enter')
    await expect.poll(() => elementIndex(win, 'Mux.dig')).toBeGreaterThanOrEqual(0)
    await expect(win.getByText(/New tunnels|Neue Tunnel/)).toBeVisible()
    await command(app, 'undo')
    expect(await elementIndex(win, 'Mux.dig')).toBe(-1)

    await clickElement(win, 10)
    await command(app, 'extract')
    await input.fill('Instruction')
    await input.press('Enter')
    await expect.poll(() => elementIndex(win, 'Instruction.dig')).toBeGreaterThanOrEqual(0)
    expect(readFileSync(resolve(folder, 'Instruction.dig'), 'utf8')).toContain('Splitter')
    await command(app, 'undo')

    await clickElement(win, 8)
    await command(app, 'extract')
    await input.fill('Bus')
    await input.press('Enter')
    await expect(win.getByText(/Driver.*shared bus|Treiber.*gemeinsamen Bus/)).toBeVisible()
    expect(existsSync(resolve(folder, 'Bus.dig'))).toBe(false)
  } finally {
    await quit(app)
  }
})

/** Opens the first of two copies of a small circuit and selects a gate in it. */
async function openMajority(app: ElectronApplication, win: Page): Promise<string> {
  const folder = mkdtempSync(resolve(tmpdir(), 'dn-extract-'))
  copyFileSync(resolve(__dirname, '../../docs/demo/Mehrheit.dig'), resolve(folder, 'First.dig'))
  copyFileSync(resolve(__dirname, '../../docs/demo/Mehrheit.dig'), resolve(folder, 'Second.dig'))
  await command(app, 'openPath', resolve(folder, 'First.dig'))
  await clickElement(win, await elementIndex(win, 'And'))
  return folder
}

test('a bundled example asks for a copy instead of a new file beside it', async () => {
  const { app, win } = await launch()
  try {
    const examples = await win.evaluate(() => (window as unknown as { __dnState: () => { examplesFolder: string } }).__dnState().examplesFolder)
    await command(app, 'openPath', resolve(examples, 'combinatorial/HalfSub.dig'))
    await command(app, 'selectAll')
    await command(app, 'extract')
    await expect(win.getByText(/Save your own copy first|Sichere zuerst eine eigene Kopie/)).toBeVisible()
    await expect(win.locator('#dn-prompt')).toHaveCount(0)
  } finally {
    await quit(app)
  }
})

test('another open circuit of the folder can use the new subcircuit at once', async () => {
  const { app, win } = await launch()
  try {
    const folder = await openMajority(app, win)
    await command(app, 'openPath', resolve(folder, 'Second.dig'))
    await command(app, 'previousTab')
    await command(app, 'extract')
    await win.locator('#dn-prompt').fill('Vote')
    await win.locator('#dn-prompt').press('Enter')
    await expect.poll(() => elementIndex(win, 'Vote.dig')).toBeGreaterThanOrEqual(0)
    await clickElement(win, await elementIndex(win, 'Vote.dig'))
    await command(app, 'copy')

    await command(app, 'nextTab')
    await win.locator('#dn-palette-search').fill('Vote')
    await expect(win.locator('.palette').getByRole('option', { name: /^Vote/ })).toBeVisible()
    await command(app, 'paste')
    const canvas = (await win.locator('.canvas').boundingBox())!
    await win.mouse.move(canvas.x + 200, canvas.y + canvas.height - 100)
    await win.mouse.click(canvas.x + 200, canvas.y + canvas.height - 100)
    await expect.poll(() => elementIndex(win, 'Vote.dig')).toBeGreaterThanOrEqual(0)
    const pins = await win.evaluate((i) => {
      type State = { activeId: number; docs: { id: number; snapshot: { elements: { pins: unknown[] }[] } }[] }
      const s = (window as unknown as { __dnState: () => State }).__dnState()
      return s.docs.find((d) => d.id === s.activeId)!.snapshot.elements[i].pins.length
    }, await elementIndex(win, 'Vote.dig'))
    expect(pins).toBeGreaterThan(1)
  } finally {
    await quit(app)
  }
})

test('a value that is still in a field goes to the new subcircuit', async () => {
  const folder = mkdtempSync(resolve(tmpdir(), 'dn-extract-'))
  writeFileSync(resolve(folder, 'Constant.dig'), `<circuit><version>2</version><attributes/><visualElements>
    <visualElement><elementName>Const</elementName><elementAttributes/><pos x="0" y="0"/></visualElement>
    <visualElement><elementName>Out</elementName><elementAttributes/><pos x="200" y="0"/></visualElement>
  </visualElements><wires><wire><p1 x="0" y="0"/><p2 x="200" y="0"/></wire></wires></circuit>`)
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', resolve(folder, 'Constant.dig'))
    await clickElement(win, 0)
    await win.locator('#attr-Value').fill('0')
    await command(app, 'extract')
    await win.locator('#dn-prompt').fill('Zero')
    await win.locator('#dn-prompt').press('Enter')
    await expect.poll(() => elementIndex(win, 'Zero.dig')).toBeGreaterThanOrEqual(0)
    expect(readFileSync(resolve(folder, 'Zero.dig'), 'utf8')).toMatch(/<string>Value<\/string>\s*<long>0<\/long>/)
  } finally {
    await quit(app)
  }
})

test('a refused name stays in the dialog', async () => {
  const { app, win } = await launch()
  try {
    await openMajority(app, win)
    await command(app, 'extract')
    const input = win.locator('#dn-prompt')
    for (const name of ['Second', 'Vote.dig']) {
      await input.fill(name)
      await input.press('Enter')
      await expect(win.locator('.toast.error').last()).toBeVisible()
      await expect(input).toBeEditable()
      await expect(input).toHaveValue(name)
    }
    await input.fill('Vote')
    await input.press('Enter')
    await expect(input).toHaveCount(0)
    await expect.poll(() => elementIndex(win, 'Vote.dig')).toBeGreaterThanOrEqual(0)
  } finally {
    await quit(app)
  }
})

test('extract a register bank and keep program memory in the processor', async () => {
  const folder = mkdtempSync(resolve(tmpdir(), 'dn-bank-'))
  cpSync(resolve(__dirname, '../../src/main/dig/processor'), folder, { recursive: true })
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', resolve(folder, 'Processor.dig'))
    await clickElement(win, await elementIndex(win, 'Register.dig'))
    await command(app, 'extract')
    const input = win.locator('#dn-prompt')
    await input.fill('Bank')
    await input.press('Enter')
    await expect.poll(() => elementIndex(win, 'Bank.dig')).toBeGreaterThanOrEqual(0)
    expect(readFileSync(resolve(folder, 'Bank.dig'), 'utf8')).toContain('Register.dig')
    await command(app, 'undo')
    expect(await elementIndex(win, 'Register.dig')).toBe(1)
    await clickElement(win, await elementIndex(win, 'ROM'))
    await command(app, 'extract')
    await input.fill('Program')
    await input.press('Enter')
    await expect(win.getByText(/Program memory ROM|Programmspeicher ROM/)).toBeVisible()
    expect(existsSync(resolve(folder, 'Program.dig'))).toBe(false)
  } finally {
    await quit(app)
  }
})

test('extract a counter while keeping its clock and tests in the parent', async () => {
  const folder = mkdtempSync(resolve(tmpdir(), 'dn-counter-'))
  const file = resolve(folder, 'Counter.dig')
  copyFileSync(resolve(__dirname, '../../src/main/dig/test/CounterWithTest.dig'), file)
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', file)
    await command(app, 'selectAll')
    await command(app, 'extract')
    const input = win.locator('#dn-prompt')
    await input.fill('TwoBit')
    await input.press('Enter')
    await expect.poll(() => elementIndex(win, 'TwoBit.dig')).toBeGreaterThanOrEqual(0)
    await expect(win.getByText(/Kept in the parent|In der Hauptschaltung geblieben/)).toBeVisible()
    expect(await elementIndex(win, 'Clock')).toBeGreaterThanOrEqual(0)
    expect(await elementIndex(win, 'Testcase')).toBeGreaterThanOrEqual(0)
    expect(await elementIndex(win, 'JK_FF')).toBe(-1)
    await command(app, 'undo')
    expect(await elementIndex(win, 'JK_FF')).toBe(1)
  } finally {
    await quit(app)
  }
})
