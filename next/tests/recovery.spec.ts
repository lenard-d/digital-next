import { expect, test, type ElectronApplication } from '@playwright/test'
import { copyFileSync, existsSync, mkdtempSync, readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { clickElement, command, crashCore, elementIndex, launch, quit } from './app'

/** Work that the interface shows must not be lost, and an export must not contain old content. */

const AUTO_SAVE_LATE = { DN_AUTO_SAVE_DELAY_MS: '600000' }
const folder = (): string => mkdtempSync(join(tmpdir(), 'dn-recovery-'))

/** The next save dialogs answer with this path. */
async function saveTo(app: ElectronApplication, filePath: string): Promise<void> {
  await app.evaluate(({ dialog }, path) => {
    dialog.showSaveDialog = async () => ({ canceled: false, filePath: path })
  }, filePath)
}

function openCopy(app: ElectronApplication): Promise<string> {
  const file = join(folder(), 'Majority.dig')
  copyFileSync(resolve(__dirname, '../../docs/demo/Mehrheit.dig'), file)
  return command(app, 'openPath', file).then(() => file)
}

test('after a crash of the core all circuits keep their unsaved work', async () => {
  const { app, win } = await launch(AUTO_SAVE_LATE)
  try {
    const file = await openCopy(app)
    const input = await elementIndex(win, 'In', 'A')
    await clickElement(win, input)
    await win.locator('#attr-Label').fill('Edited')
    await win.locator('#attr-Label').press('Enter')
    await expect.poll(() => elementIndex(win, 'In', 'Edited')).toBe(input)

    // An untitled circuit, made from a table.
    await command(app, 'tableEditor')
    await win.locator('.analysis tbody td.cell').first().click()
    await expect(win.locator('.analysis tbody td.cell').first()).toHaveText('1')
    await win.locator('.analysis .create-row .primary').click()
    await expect(win.locator('.tab')).toHaveCount(2)
    await app.evaluate(({ dialog }) => {
      dialog.showMessageBox = async () => ({ response: 2, checkboxChecked: false })
    })
    await win.keyboard.press('Escape')
    await expect(win.locator('.analysis')).toHaveCount(0)

    // Text that is still in the field stays there.
    await clickElement(win, await elementIndex(win, 'In'))
    await win.locator('#attr-Label').fill('Typed')
    await crashCore(app, win)
    await expect(win.locator('#attr-Label')).toHaveValue('Typed')

    const untitled = join(folder(), 'Untitled.dig')
    await saveTo(app, untitled)
    await command(app, 'save')
    await expect.poll(() => existsSync(untitled)).toBe(true)
    expect(readFileSync(untitled, 'utf8')).toContain('<string>Typed</string>')

    await win.locator('.tab', { hasText: 'Majority' }).click()
    expect(readFileSync(file, 'utf8')).not.toContain('Edited')
    await command(app, 'save')
    expect(readFileSync(file, 'utf8')).toContain('<string>Edited</string>')
    await command(app, 'simStart')
    await expect(win.locator('.simbar')).toBeVisible()
    await expect(win.locator('.simbar.error')).toHaveCount(0)
  } finally {
    await quit(app)
  }
})

test('after a crash of the core Delete removes no other wire than the selected one', async () => {
  const { app, win } = await launch(AUTO_SAVE_LATE)
  type Wire = { x1: number; y1: number; x2: number; y2: number }
  type Doc = { selection: { elements: number[]; wires: number[] }; view: { x: number; y: number; scale: number }; snapshot: { version: number; elements: unknown[]; wires: Wire[] } }
  const doc = (): Promise<Doc> => win.evaluate(() => (window as unknown as { __dnState: () => { docs: Doc[] } }).__dnState().docs.at(-1)!)
  try {
    const file = join(folder(), 'FullSubNaive.dig')
    copyFileSync(resolve(__dirname, '../resources/examples/combinatorial/FullSubNaive.dig'), file)
    await command(app, 'openPath', file)
    await expect.poll(async () => (await doc()).snapshot.wires.length).toBeGreaterThan(0)
    const { version } = (await doc()).snapshot
    await command(app, 'selectAll')
    await win.keyboard.press('ArrowRight')
    await expect.poll(async () => (await doc()).snapshot.version).toBeGreaterThan(version)
    await win.keyboard.press('Escape')

    // Wire 5 gets another number when the core loads the circuit again.
    const { view, snapshot } = await doc()
    const w = snapshot.wires[5]
    const box = (await win.locator('.canvas').boundingBox())!
    await win.mouse.click(box.x + ((w.x1 + w.x2) / 2) * view.scale + view.x, box.y + ((w.y1 + w.y2) / 2) * view.scale + view.y)
    await expect.poll(async () => (await doc()).selection).toEqual({ elements: [], wires: [5] })

    await crashCore(app, win)
    await expect.poll(async () => (await doc()).snapshot.version).toBeGreaterThan(snapshot.version)
    const restored = (await doc()).snapshot
    const place = (x: Wire): number[] => [x.x1, x.y1, x.x2, x.y2]
    expect(place(restored.wires[5])).not.toEqual(place(w))
    await win.keyboard.press('Delete')
    await win.waitForTimeout(500)
    expect((await doc()).snapshot.wires.map(place)).toEqual(restored.wires.map(place))
    expect((await doc()).snapshot.elements).toHaveLength(snapshot.elements.length)
  } finally {
    await quit(app)
  }
})

test('after a crash of the core a state machine and a truth table keep their unsaved work', async () => {
  const { app, win } = await launch(AUTO_SAVE_LATE)
  try {
    await command(app, 'fsm')
    for (let n = 1; n <= 2; n++) {
      await win.locator('.toolbar .tool').first().click()
      await expect(win.locator('.fsm-state')).toHaveCount(n)
    }
    await command(app, 'tableEditor')
    const cells = win.locator('.analysis tbody td.cell')
    await cells.first().click()
    await expect(cells.first()).toHaveText('1')
    await crashCore(app, win)
    await cells.nth(1).click()
    await expect(cells.nth(1)).toHaveText('1')
    await expect(cells.first()).toHaveText('1')
    const table = join(folder(), 'Table.tru')
    await saveTo(app, table)
    await win.locator('.analysis header').getByRole('button', { name: /^(Save|Sichern)$/ }).click()
    await expect.poll(() => existsSync(table)).toBe(true)
    await win.getByRole('dialog').press('Escape')
    await expect(win.getByRole('dialog')).toHaveCount(0)

    await win.locator('.toolbar .tool').first().click()
    await expect(win.locator('.fsm-state')).toHaveCount(3)
    const machine = join(folder(), 'Machine.fsm')
    await saveTo(app, machine)
    await command(app, 'save')
    expect(readFileSync(machine, 'utf8').match(/<state>/g)).toHaveLength(3)
  } finally {
    await quit(app)
  }
})

test('a tab that stops the core again does not make it start without end', async () => {
  const { app, win } = await launch(AUTO_SAVE_LATE)
  try {
    const file = await openCopy(app)
    await clickElement(win, await elementIndex(win, 'In', 'A'))
    await win.locator('#attr-Label').fill('Edited')
    await win.locator('#attr-Label').press('Enter')
    await expect.poll(() => elementIndex(win, 'In', 'Edited')).toBeGreaterThanOrEqual(0)
    // The core stops during each try to open the circuit again.
    await app.evaluate(({ ipcMain }) => {
      type Handler = (e: { sender: { send: (...a: unknown[]) => void } }, method: string, params: unknown) => Promise<unknown>
      const handlers = (ipcMain as unknown as { _invokeHandlers: Map<string, Handler> })._invokeHandlers
      const request = handlers.get('sidecar:request')!
      const state = { tries: 0, broken: true }
      Object.assign(globalThis, { state })
      handlers.set('sidecar:request', async (e, method, params) => {
        if (method !== 'doc.restore' || !state.broken) return request(e, method, params)
        state.tries++
        e.sender.send('sidecar:event', 'sidecar.exit', {})
        return { ok: false, error: { message: 'stopped', detail: '' } }
      })
    })
    await crashCore(app, win)
    await expect(win.getByText(/^(Not restored|Nicht wiederhergestellt): Majority/)).toBeVisible()
    await win.waitForTimeout(500)
    expect(await app.evaluate(() => (globalThis as unknown as { state: { tries: number } }).state.tries)).toBe(1)

    // Save tries again and writes the work.
    await app.evaluate(() => { (globalThis as unknown as { state: { broken: boolean } }).state.broken = false })
    await command(app, 'save')
    expect(readFileSync(file, 'utf8')).toContain('<string>Edited</string>')
  } finally {
    await quit(app)
  }
})

test('a ZIP export has the open circuit and never an old subcircuit', async () => {
  const { app, win } = await launch(AUTO_SAVE_LATE)
  try {
    const file = await openCopy(app)
    await clickElement(win, await elementIndex(win, 'And'))
    await command(app, 'extract')
    await win.locator('#dn-prompt').fill('Vote')
    await win.locator('#dn-prompt').press('Enter')
    await expect.poll(() => elementIndex(win, 'Vote.dig')).toBeGreaterThanOrEqual(0)
    expect(readFileSync(file, 'utf8')).not.toContain('Vote.dig')
    const zip = join(folder(), 'Export.zip')
    await saveTo(app, zip)

    const child = join(file, '..', 'Vote.dig')
    await command(app, 'openPath', child)
    await clickElement(win, await elementIndex(win, 'In'))
    await win.keyboard.press('ArrowLeft')
    await expect(win.locator('.tab.active')).toHaveClass(/modified/)
    await win.locator('.tab', { hasText: 'Majority' }).click()
    await command(app, 'exportZip')
    await expect(win.getByText(/^(Not exported. Save first|Nicht exportiert. Sichere zuerst): Vote.dig/)).toBeVisible()
    expect(existsSync(zip)).toBe(false)

    await win.locator('.tab', { hasText: 'Vote' }).click()
    await command(app, 'save')
    await win.locator('.tab', { hasText: 'Majority' }).click()
    await command(app, 'exportZip')
    expect(existsSync(zip)).toBe(true)
  } finally {
    await quit(app)
  }
})
