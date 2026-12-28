import { expect, test, type ElectronApplication, type Locator, type Page } from '@playwright/test'
import { execFileSync } from 'node:child_process'
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, quit } from './app'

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

/** Holds the answer to the next request of this kind until release(). With `answer`, the core never sees the request. */
async function hold(app: ElectronApplication, method: string, answer?: unknown): Promise<void> {
  await app.evaluate(({ ipcMain }, [held, result]) => {
    type Handler = (e: unknown, method: string, params: unknown) => Promise<unknown>
    const handlers = (ipcMain as unknown as { _invokeHandlers: Map<string, Handler> })._invokeHandlers
    const request = handlers.get('sidecar:request')!
    let open = true
    handlers.set('sidecar:request', async (e, m, params) => {
      const type = (params as { type?: string } | undefined)?.type
      if ((type ? `${m} ${type}` : m) !== held || !open) return request(e, m, params)
      open = false
      const reply = result === undefined ? await request(e, m, params) : { ok: true, result }
      await new Promise<void>((done) => Object.assign(globalThis, { __release: done }))
      return reply
    })
  }, [method, answer] as const)
}
async function release(app: ElectronApplication, win: Page): Promise<void> {
  await expect.poll(() => app.evaluate(() => '__release' in globalThis)).toBe(true)
  await app.evaluate(() => {
    const g = globalThis as unknown as { __release?: () => void }
    g.__release!()
    delete g.__release
  })
  await win.waitForTimeout(400)
}
const refused = { outdated: true }
const tab = (win: Page, name: string): Promise<void> => win.locator('.tab', { hasText: name }).click()

test('the order of one circuit does not go to the next tab', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', circuitFile('Second', inputs(1).reverse()))
  await command(app, 'openPath', circuitFile('First', inputs(1)))
  const names = win.locator('.order-list .name')
  await command(app, 'orderInputs')
  await win.locator('.order-list').focus()
  await win.keyboard.press('Alt+ArrowDown')
  await expect(names).toHaveText(['B', 'A', 'C'])
  await hold(app, 'edit.order')
  await command(app, 'nextTab')
  await win.locator('.order-sheet .primary').click({ force: true })
  await release(app, win)
  if (await names.count()) await win.locator('.order-sheet .icon-button').click()
  await command(app, 'orderInputs')
  await expect(names).toHaveText(['C', 'B', 'A'])
  await quit(app)
})

test('the value of an input does not go to the next simulation', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', circuitFile('Restart', inputs(8)))
  await command(app, 'simStart')
  const field = win.locator('#dn-input-value')
  await clickElement(win, 0)
  await field.fill('7')
  await command(app, 'simStop')
  await command(app, 'orderInputs')
  await win.locator('.order-list').focus()
  await win.keyboard.press('Alt+ArrowDown')
  await win.keyboard.press('Enter')
  await expect(win.locator('.order-sheet')).toHaveCount(0)
  await command(app, 'simStart')
  if (await field.count()) await field.press('Enter')
  for (const input of ['A', 'B']) {
    await clickElement(win, await elementIndex(win, 'In', input))
    await expect(win.locator('.input-popover label')).toContainText(input)
    await expect(field).toHaveValue('0')
    await field.press('Escape')
  }
  await quit(app)
})

test('a value field that opens late does not appear in the next simulation', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', circuitFile('LateField', inputs(8)))
  await command(app, 'simStart')
  await hold(app, 'sim.mouse click')
  await clickElement(win, 0)
  // Not with menu commands, because these count as done only after the held answer.
  await win.locator('.toolbar .stop').click()
  await expect(win.locator('.toolbar .stop')).toHaveCount(0)
  await win.locator('.toolbar .primary').click()
  await expect(win.locator('.toolbar .stop')).toBeVisible()
  await release(app, win)
  await expect(win.locator('.input-popover')).toHaveCount(0)
  await quit(app)
})

test('a refused inversion can be tried again and is saved', async () => {
  const { app, win } = await launch()
  const file = circuitFile('Again', [part('And', 200, int('Inputs', 3))])
  await command(app, 'openPath', file)
  await clickElement(win, 0)
  const box = win.locator('#attr-inverterConfig input').first()
  await win.locator('.disclosure').click()
  await hold(app, 'doc.setAttrs', refused)
  await box.click()
  await release(app, win)
  await expect(box).not.toBeChecked()
  await box.click()
  await expect(box).toBeChecked()
  await command(app, 'save')
  expect(readFileSync(file, 'utf8')).toContain('inverterConfig')
  await quit(app)
})

test('no pin number is given twice if a click is refused late', async () => {
  const { app, win } = await launch()
  const file = circuitFile('Pins', [...inputs(1), part('In', 500, label('D'))])
  await command(app, 'openPath', file)
  await command(app, 'pinWizard')
  await hold(app, 'edit.setPinNumber', refused)
  await clickElement(win, 0)
  await clickElement(win, 1)
  await release(app, win)
  await clickElement(win, 2)
  await clickElement(win, 3)
  await command(app, 'save')
  const pins = [...readFileSync(file, 'utf8').matchAll(/<string>pinNumber<\/string>\s*<string>(\d+)</g)].map((m) => m[1])
  expect(pins).toEqual(['2', '3', '4'])
  await quit(app)
})

test('the properties of one part take no input for the next part', async () => {
  const { app, win } = await launch()
  const file = circuitFile('Parts', [part('And', 200, int('Inputs', 3)), part('And', 400, int('Inputs', 3))])
  await command(app, 'openPath', file)
  await clickElement(win, 0)
  const boxes = win.locator('#attr-inverterConfig input')
  await win.locator('.disclosure').click()
  await boxes.nth(0).click()
  await expect(boxes.nth(0)).toBeChecked()
  await win.waitForTimeout(300)
  await hold(app, 'doc.attrs')
  await clickElement(win, 1)
  const b = (await boxes.nth(1).boundingBox())!
  await win.mouse.click(b.x + b.width / 2, b.y + b.height / 2)
  await release(app, win)
  await expect(boxes.nth(0)).not.toBeChecked()
  await command(app, 'save')
  expect(readFileSync(file, 'utf8').match(/<string>inverterConfig</g)).toHaveLength(1)
  await quit(app)
})

test('late statistics do not appear in another tab', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', circuitFile('Second', [...inputs(1).slice(0, 1), part('Not', 200, '')]))
  await command(app, 'openPath', circuitFile('First', [...inputs(1).slice(0, 2), part('Not', 200, ''), part('Not', 300, '')]))
  await hold(app, 'analyse.stats')
  await command(app, 'stats')
  await command(app, 'nextTab')
  const table = win.locator('.stats table')
  await expect(table).toBeVisible()
  const second = await table.innerText()
  await release(app, win)
  expect(await table.innerText()).toBe(second)
  await quit(app)
})

test('a late comparison does not appear in another tab', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', circuitFile('First', inputs(1)))
  await command(app, 'openPath', circuitFile('Second', inputs(1)))
  await command(app, 'selectAll')
  await command(app, 'delete')
  await hold(app, 'doc.compare')
  const done = command(app, 'compareOpened')
  await win.waitForTimeout(300)
  await tab(win, 'First')
  await release(app, win)
  await done
  await expect(win.locator('dialog.comparison')).toHaveCount(0)
  await quit(app)
})

test('late help does not replace the help that is chosen now', async () => {
  const { app, win } = await launch()
  await command(app, 'new')
  await command(app, 'componentHelp')
  const items = win.locator('.help-items button')
  const title = win.locator('.help-article h3')
  await expect(title).toBeVisible()
  await hold(app, 'lib.help')
  await items.nth(3).click()
  await items.nth(5).click()
  const name = (await items.nth(5).innerText()).trim()
  await expect(title).toHaveText(name)
  await release(app, win)
  await expect(title).toHaveText(name)
  await quit(app)
})

test('the memory view belongs to one simulation', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', resolve(__dirname, '../../src/main/dig/processor/core/Memory.dig'))
  await command(app, 'simStart')
  const ram = await win.evaluate(() => {
    type S = { docs: { snapshot: { elements: { name: string }[] } }[] }
    return (window as unknown as { __dnState: () => S }).__dnState().docs[0].snapshot.elements.findIndex((e) => e.name.startsWith('RAM'))
  })
  await clickElement(win, ram)
  const sheet = win.locator('.memory-sheet')
  await expect(sheet).toBeVisible()
  await command(app, 'simStop')
  await expect(sheet).toHaveCount(0)
  await command(app, 'simStart')
  await win.waitForTimeout(300)
  await expect(sheet).toHaveCount(0)
  await quit(app)
})

test('late test results do not open a closed sheet again', async () => {
  const { app, win } = await launch()
  await app.evaluate(({ dialog }, path) => {
    dialog.showOpenDialog = (async () => ({ canceled: false, filePaths: [path] })) as unknown as typeof dialog.showOpenDialog
  }, mkdtempSync(join(tmpdir(), 'dn-late-')))
  await hold(app, 'test.folder')
  const done = command(app, 'runFolderTests')
  const sheet = win.locator('[role="dialog"]')
  await expect(sheet).toBeVisible()
  await sheet.locator('button').first().click()
  await expect(sheet).toHaveCount(0)
  await release(app, win)
  await done
  await expect(sheet).toHaveCount(0)
  await quit(app)
})

test('a circuit that is created late does not close a newer table', async () => {
  const { app, win } = await launch()
  const sheet = win.locator('[role="dialog"]')
  await command(app, 'tableEditor')
  await expect(sheet.locator('table').first()).toBeVisible()
  await hold(app, 'table.createCircuit')
  await sheet.locator('.create-row .primary').click()
  const done = command(app, 'tableEditor')
  await win.waitForTimeout(300)
  await release(app, win)
  await done
  await expect(win.locator('.tab')).toHaveCount(1)
  await expect(sheet).toBeVisible()
  await quit(app)
})

test('late settings do not appear on the other settings page', async () => {
  const { app } = await launch()
  const opened = app.waitForEvent('window')
  await command(app, 'settings')
  const settings = await opened
  const list = settings.locator('.settings-list')
  await expect(list.locator('.setting')).not.toHaveCount(0)
  const general = await list.innerText()
  await hold(app, 'svgSettings.get')
  await settings.getByRole('tab').nth(1).click()
  await settings.getByRole('tab').nth(0).click()
  await expect(list.locator('.setting')).not.toHaveCount(0)
  await release(app, settings)
  expect(await list.innerText()).toBe(general)
  await quit(app)
})

const labelField = (win: Page): Locator => win.locator('#attr-Label')

/** Selects a part and waits until its properties are loaded. */
async function select(win: Page, i: number, name: string): Promise<void> {
  await clickElement(win, i)
  await expect(labelField(win)).toHaveValue(name)
}

test('a double click on a part that is still loading leads to its first field', async () => {
  const { app, win } = await launch()
  const file = circuitFile('Focus', inputs(1))
  await command(app, 'openPath', file)
  await select(win, 0, 'A')
  await hold(app, 'doc.attrs')
  const b = (await win.locator('.elements > g').nth(1).boundingBox())!
  await win.mouse.dblclick(b.x + b.width / 2, b.y + b.height / 2)
  await win.keyboard.press('Backspace')
  await release(app, win)
  await expect(labelField(win)).toHaveValue('B')
  await expect(win.locator('.inspector :focus')).toHaveCount(1)
  await win.keyboard.press('Backspace')
  await win.waitForTimeout(300)
  expect(await labels(win, file)).toEqual(['A', 'B', 'C'])
  await quit(app)
})

test('a click on a field that is still loading leads to this field', async () => {
  const { app, win } = await launch()
  const file = circuitFile('Focus', inputs(1))
  await command(app, 'openPath', file)
  await select(win, 0, 'A')
  await hold(app, 'doc.attrs')
  const box = (await labelField(win).boundingBox())!
  await clickElement(win, 1)
  await win.mouse.click(box.x + box.width / 2, box.y + box.height / 2)
  await win.keyboard.press('Backspace')
  await release(app, win)
  await expect(labelField(win)).toBeFocused()
  await win.keyboard.press('End')
  await win.keyboard.type('2')
  await win.keyboard.press('Enter')
  await expect.poll(() => labels(win, file)).toEqual(['A', 'B2', 'C'])

  // Without a request for a field, Backspace deletes the selected part at once, as before.
  await select(win, 0, 'A')
  await hold(app, 'doc.attrs')
  await clickElement(win, 2)
  await win.keyboard.press('Backspace')
  await expect.poll(() => labels(win, file)).toEqual(['A', 'B2'])
  await release(app, win)
  await quit(app)
})

test('the table takes no edits that a new circuit would drop', async () => {
  const { app, win } = await launch()
  await command(app, 'tableEditor')
  const sheet = win.locator('.sheet.analysis')
  const cell = sheet.locator('td.cell').first()
  const press = async (): Promise<void> => {
    const r = (await cell.boundingBox())!
    await win.mouse.click(r.x + r.width / 2, r.y + r.height / 2)
  }
  await expect(cell).toHaveText('0')

  // After an error the user can go on at once.
  const expression = sheet.locator('.expr-input input')
  await expression.fill('Y = (')
  await expression.press('Enter')
  await expect(sheet.getByRole('alert')).toBeVisible()
  await expect(expression).toBeFocused()

  await hold(app, 'table.createCircuit')
  await sheet.locator('.create-row .primary').click()
  await press()
  await win.keyboard.press('1')
  await win.waitForTimeout(300)
  await expect(cell).toHaveText('0')
  await release(app, win)
  await expect(sheet).toHaveCount(0)
  await expect(win.locator('.tab')).toHaveCount(1)
  await quit(app)
})
