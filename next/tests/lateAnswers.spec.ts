import { expect, test, type ElectronApplication, type Page } from '@playwright/test'
import { execFileSync } from 'node:child_process'
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { clickElement, command, launch, quit } from './app'

/** What the user does while an answer of the core is on its way must not be lost or undone by it. */

const part = (name: string, y: number, attrs: string): string =>
  `<visualElement><elementName>${name}</elementName><elementAttributes>${attrs}</elementAttributes><pos x="200" y="${y}"/></visualElement>`
const label = (text: string): string => `<entry><string>Label</string><string>${text}</string></entry>`
const int = (key: string, n: number): string => `<entry><string>${key}</string><int>${n}</int></entry>`

function circuitFile(name: string, parts: string[]): string {
  const file = join(mkdtempSync(join(tmpdir(), 'dn-late-')), `${name}.dig`)
  writeFileSync(
    file,
    `<?xml version="1.0" encoding="utf-8"?>
<circuit><version>2</version><attributes/><visualElements>${parts.join('')}</visualElements><wires/><measurementOrdering/></circuit>`,
  )
  return file
}

const inputs = (bits: number): string[] => ['A', 'B', 'C'].map((l, i) => part('In', 200 + i * 100, label(l) + (bits > 1 ? int('Bits', bits) : '')))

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

test('the order sheet takes no changes while it applies, and a late answer closes no other sheet', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', circuitFile('Order', [...inputs(1), part('Out', 500, label('Y'))]))
  await delayAnswers(app, 'edit.setOrder')
  const names = win.locator('.order-list .name')
  await command(app, 'orderInputs')
  await expect(names).toHaveText(['A', 'B', 'C'])
  await win.locator('.order-list').focus()
  await win.keyboard.press('Alt+ArrowDown')
  await win.keyboard.press('Enter')
  await win.keyboard.press('Alt+ArrowDown')
  await expect(names).toHaveText(['B', 'A', 'C'])
  await expect(win.locator('.order-sheet')).toHaveCount(0)

  await command(app, 'orderInputs')
  await expect(names).toHaveText(['B', 'A', 'C'])
  await win.locator('.order-list').focus()
  await win.keyboard.press('Enter')
  await win.keyboard.press('Escape')
  // This menu command counts as done only after the late answer.
  await command(app, 'orderOutputs')
  await win.waitForTimeout(300)
  await expect(names).toHaveText(['Y'])
  await quit(app)
})

test('the value of an input takes no text while it applies, and a late answer closes no other input', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', circuitFile('Value', inputs(8)))
  await command(app, 'simStart')
  await delayAnswers(app, 'sim.setValue')
  const popover = win.locator('.input-popover')
  const field = win.locator('#dn-input-value')
  await clickElement(win, 0)
  await field.fill('5')
  await field.press('Enter')
  await win.keyboard.type('7')
  await expect(field).toHaveValue('5')
  await expect(popover).toHaveCount(0)

  await clickElement(win, 0)
  await field.fill('6')
  await field.press('Enter')
  await field.press('Escape')
  await clickElement(win, 1)
  await field.fill('9')
  await win.waitForTimeout(1800)
  await expect(popover.locator('label')).toContainText('B')
  await expect(field).toHaveValue('9')

  // Another input starts with its own value.
  await clickElement(win, 2)
  await expect(popover.locator('label')).toContainText('C')
  await expect(field).not.toHaveValue('9')
  await quit(app)
})

test('two quick clicks on inverted inputs keep both, and a refused click goes back', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', circuitFile('Invert', [part('And', 200, int('Inputs', 3))]))
  await clickElement(win, 0)
  const boxes = win.locator('#attr-inverterConfig input')
  const checked = (): Promise<boolean[]> => boxes.evaluateAll((all) => all.map((b) => (b as HTMLInputElement).checked))
  if (!(await boxes.first().isVisible())) await win.locator('.disclosure').click()
  await expect(boxes).toHaveCount(3)
  await delayAnswers(app, 'doc.setAttrs')
  await boxes.nth(0).click()
  await boxes.nth(1).click()
  expect(await checked()).toEqual([true, true, false])
  await win.waitForTimeout(2000)
  expect(await checked()).toEqual([true, true, false])

  await app.evaluate(({ ipcMain }) => {
    type Handler = (e: unknown, method: string, params: unknown) => Promise<unknown>
    const handlers = (ipcMain as unknown as { _invokeHandlers: Map<string, Handler> })._invokeHandlers
    const request = handlers.get('sidecar:request')!
    handlers.set('sidecar:request', async (e, m, params) => (m === 'doc.setAttrs' ? { ok: true, result: { outdated: true } } : request(e, m, params)))
  })
  await boxes.nth(2).click()
  await expect(win.locator('.toast.error')).toBeVisible()
  await expect.poll(checked).toEqual([true, true, false])
  await quit(app)
})

/** Ends the Java process, as a crash does. The next request starts a new one. */
async function crashCore(app: ElectronApplication, win: Page): Promise<void> {
  const parent = String(app.process().pid)
  const processes = execFileSync('ps', ['-A', '-o', 'pid=,ppid=,args='], { encoding: 'utf8' }).split('\n').map((l) => l.trim().split(/\s+/))
  const core = processes.find(([, ppid, ...args]) => ppid === parent && args.includes('de.neemann.digital.next.Sidecar'))!
  process.kill(Number(core[0]), 'SIGKILL')
  await expect(win.locator('.toast.error')).toBeVisible()
}

/** The labels of the parts in the tab of a file, also if it is not the active tab. */
async function labels(win: Page, file: string): Promise<string[]> {
  return win.evaluate((path) => {
    type S = { docs: { snapshot: { file: string; elements: { label: string }[] } }[] }
    const s = (window as unknown as { __dnState: () => S }).__dnState()
    return s.docs.find((d) => d.snapshot.file === path)!.snapshot.elements.map((e) => e.label)
  }, file)
}

async function openAndRename(app: ElectronApplication, win: Page, file: string): Promise<void> {
  await command(app, 'openPath', file)
  await clickElement(win, 0)
  const field = win.locator('#attr-Label')
  await expect(field).toHaveValue('A')
  await expect(field).toBeEditable()
  await field.fill('New')
  await field.press('Enter')
  await expect.poll(() => labels(win, file)).toEqual(['New', 'B', 'C'])
}

test('after a crash of the core a new tab is not locked like a tab that was closed before', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', circuitFile('Closed', inputs(1)))
  await command(app, 'closeTab')
  await expect(win.locator('.tab')).toHaveCount(0)
  await crashCore(app, win)
  await openAndRename(app, win, circuitFile('Next', inputs(1)))
  await quit(app)
})

test('after a crash of the core an old tab and a new tab stay separate', async () => {
  const { app, win } = await launch()
  const old = circuitFile('Old', inputs(1))
  const before = readFileSync(old, 'utf8')
  await command(app, 'openPath', old)
  await crashCore(app, win)
  await openAndRename(app, win, circuitFile('Next', inputs(1)))
  expect(await labels(win, old)).toEqual(['A', 'B', 'C'])
  // The new core does not know the old circuit, so Save must not write another one into its file.
  await win.locator('.tab', { hasText: 'Old' }).click()
  await command(app, 'save')
  expect(readFileSync(old, 'utf8')).toBe(before)
  await quit(app)
})
