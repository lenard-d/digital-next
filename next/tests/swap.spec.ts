import { expect, test } from '@playwright/test'
import { copyFileSync, mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, quit } from './app'
import type { ElectronApplication, Page } from '@playwright/test'

const DEMO = resolve(__dirname, '../../docs/demo/Mehrheit.dig')
const COUNTER = resolve(__dirname, '../../src/main/dig/sequential/Counter-D.dig')

type Doc = { selection: { elements: number[] }; snapshot: { canUndo: boolean; elements: { name: string }[]; wires: object[] } }

async function doc(win: Page): Promise<Doc> {
  return win.evaluate(() => {
    const s = (window as unknown as { __dnState: () => { activeId: number; docs: (Doc & { id: number })[] } }).__dnState()
    return s.docs.find((d) => d.id === s.activeId)!
  })
}
const names = async (win: Page): Promise<string[]> => (await doc(win)).snapshot.elements.map((e) => e.name)

async function open(path: string): Promise<{ app: ElectronApplication; win: Page }> {
  const r = await launch()
  await command(r.app, 'openPath', path)
  await expect(r.win.locator('.elements > g')).not.toHaveCount(0)
  return r
}

test('X swaps a gate with the keyboard, and one undo brings it back', async () => {
  const { app, win } = await open(DEMO)
  const and = await elementIndex(win, 'And')
  await clickElement(win, and)
  await win.keyboard.press('x')
  const list = win.locator('.popover.swap [role="listbox"]')
  await expect(list).toBeFocused()
  await expect(win.locator('.popover.swap [role="option"]')).toHaveCount(5)

  // Escape closes the list and nothing else.
  await win.keyboard.press('Escape')
  await expect(win.locator('.popover.swap')).toHaveCount(0)
  expect((await doc(win)).selection.elements).toEqual([and])
  expect((await doc(win)).snapshot.canUndo).toBe(false)

  await win.keyboard.press('x')
  await expect(list).toBeFocused()
  await win.keyboard.press('ArrowDown')
  await expect(win.locator('[role="option"][aria-selected="true"]')).toHaveCount(1)
  await win.keyboard.press('ArrowUp')
  await win.keyboard.press('Enter')
  await expect.poll(async () => (await names(win))[and]).toBe('NAnd')
  await expect(win.locator('.popover.swap')).toHaveCount(0)
  expect((await doc(win)).selection.elements).toEqual([and])

  await win.keyboard.press('ControlOrMeta+z')
  await expect.poll(async () => (await names(win))[and]).toBe('And')
  expect((await doc(win)).snapshot.canUndo).toBe(false)
  await quit(app)
})

test('the list shows which wire gets loose before the swap', async () => {
  const { app, win } = await open(COUNTER)
  const ff = await elementIndex(win, 'D_FF')
  await clickElement(win, ff)
  await command(app, 'swapPart')
  const jk = win.locator('.popover.swap [role="option"]').filter({ hasText: 'J, K' }).first()
  await jk.hover()
  await expect(jk).toHaveAttribute('aria-selected', 'true')
  await expect(jk.locator('.loose')).toContainText('D')
  await expect(win.locator('.swap-marks line')).not.toHaveCount(0)
  expect((await names(win))[ff]).toBe('D_FF')

  // A click beside the list closes it without a change.
  const canvas = (await win.locator('.canvas').boundingBox())!
  await win.mouse.click(canvas.x + 5, canvas.y + canvas.height - 5)
  await expect(win.locator('.popover.swap')).toHaveCount(0)
  expect((await doc(win)).snapshot.canUndo).toBe(false)
  await quit(app)
})

test('the context menu swaps several equal gates, and different parts get an explanation', async () => {
  const { app, win } = await open(DEMO)
  await app.evaluate(({ ipcMain }) => {
    const g = globalThis as unknown as { menu: string[] }
    ipcMain.removeHandler('menu:context')
    ipcMain.handle('menu:context', (_e, items: { id: string }[]) => void (g.menu = items.map((i) => i.id)))
  })
  const menu = (): Promise<string[] | undefined> => app.evaluate(() => (globalThis as unknown as { menu?: string[] }).menu)
  const ands = (await names(win)).flatMap((n, i) => (n === 'And' ? [i] : []))
  expect(ands.length).toBeGreaterThan(1)
  await clickElement(win, ands[0])
  await win.keyboard.down('Shift')
  for (const i of ands.slice(1)) await clickElement(win, i)
  await win.keyboard.up('Shift')
  const b = (await win.locator('.elements > g').nth(ands[0]).boundingBox())!
  await win.mouse.click(b.x + b.width / 2, b.y + b.height / 2, { button: 'right' })
  await expect.poll(menu).toContain('swapPart')
  await command(app, 'swapPart')
  await expect(win.locator('.swap-title')).toContainText(`${ands.length} ×`)
  await win.locator('.popover.swap [role="option"]').first().click()
  await expect.poll(async () => (await names(win)).filter((n) => n === 'NAnd').length).toBe(ands.length)

  await command(app, 'selectAll')
  await win.keyboard.press('x')
  await expect(win.locator('.toast')).toHaveCount(1)
  await expect(win.locator('.popover.swap')).toHaveCount(0)
  await quit(app)
})

test('the list says that tests and other circuits lose an input', async () => {
  const { app, win } = await open(DEMO)
  const inputs = (await names(win)).flatMap((n, i) => (n === 'In' ? [i] : []))
  await command(app, 'selectAll')
  await win.evaluate((elements) => {
    const s = (window as unknown as { __dnState: () => { activeId: number; setDoc: (id: number, f: () => object) => void } }).__dnState()
    s.setDoc(s.activeId, () => ({ selection: { elements, wires: [] } }))
  }, inputs.slice(0, 1))
  await win.keyboard.press('x')
  const options = win.locator('.popover.swap [role="option"]')
  // A clock is still an input. A constant, ground, supply, button and DIP switch are not.
  await expect(options).toHaveCount(6)
  await expect(options.filter({ hasText: /: A$/ })).toHaveCount(5)
  await quit(app)
})

test('auto save does not close the list', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'dn-swap-'))
  copyFileSync(DEMO, join(dir, 'Mehrheit.dig'))
  const { app, win } = await open(join(dir, 'Mehrheit.dig'))
  const and = await elementIndex(win, 'And')
  await clickElement(win, and)
  await win.keyboard.press('r')
  const tab = win.locator('.tab.active')
  await expect(tab).toHaveClass(/modified/)
  await win.keyboard.press('x')
  const list = win.locator('.popover.swap [role="listbox"]')
  await expect(list).toBeFocused()
  await expect(tab).not.toHaveClass(/modified/)
  await expect(list).toBeFocused()
  await win.keyboard.press('Enter')
  await expect.poll(async () => (await names(win))[and]).toBe('NAnd')
  await quit(app)
  rmSync(dir, { recursive: true })
})
