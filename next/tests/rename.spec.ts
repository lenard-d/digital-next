import { expect, test } from '@playwright/test'
import { copyFileSync, mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { command, elementIndex, launch, quit } from './app'
import type { Page } from '@playwright/test'

const EXAMPLES = resolve(__dirname, '../../src/main/dig')

type Doc = { snapshot: { canUndo: boolean; elements: { name: string; label?: string }[] } }

async function doc(win: Page): Promise<Doc> {
  return win.evaluate(() => {
    const s = (window as unknown as { __dnState: () => { activeId: number; docs: (Doc & { id: number })[] } }).__dnState()
    return s.docs.find((d) => d.id === s.activeId)!
  })
}

/** Clicks the body of a part. The label beside it does not select it. */
async function clickBody(win: Page, index: number): Promise<void> {
  const canvas = (await win.locator('.canvas').boundingBox())!
  const p = await win.evaluate((i) => {
    type D = { id: number; view: { x: number; y: number; scale: number }; snapshot: { elements: { box: number[] }[] } }
    const s = (window as unknown as { __dnState: () => { activeId: number; docs: D[] } }).__dnState()
    const d = s.docs.find((x) => x.id === s.activeId)!
    const b = d.snapshot.elements[i].box
    return { x: ((b[0] + b[2]) / 2) * d.view.scale + d.view.x, y: ((b[1] + b[3]) / 2) * d.view.scale + d.view.y }
  }, index)
  await win.mouse.click(canvas.x + p.x, canvas.y + p.y)
}

test('N renames an input with its test case and shows the circuits that use it', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'dn-rename-'))
  for (const f of ['HalfAdder.dig', 'FullSub.dig']) copyFileSync(join(EXAMPLES, 'combinatorial', f), join(dir, f))
  const parent = readFileSync(join(dir, 'FullSub.dig'), 'utf8')
  const { app, win } = await launch()
  await command(app, 'openPath', join(dir, 'HalfAdder.dig'))
  await expect(win.locator('.elements > g')).not.toHaveCount(0)
  const a = await elementIndex(win, 'In', 'A')
  await clickBody(win, a)
  await win.keyboard.press('n')
  const input = win.locator('#dn-rename')
  await expect(input).toBeFocused()
  await expect(input).toHaveValue('A')
  await expect(win.locator('.rename-files')).toContainText('FullSub.dig')

  // A name that another part has is refused.
  const apply = win.locator('.rename-sheet .primary')
  await win.keyboard.type('B')
  await expect(win.locator('.rename-info .error')).toHaveCount(1)
  await expect(apply).toBeDisabled()
  await win.keyboard.press('Enter')
  await expect(input).toBeVisible()

  await input.fill('Left')
  await expect(win.locator('.rename-info .error')).toHaveCount(0)
  await expect(apply).toBeEnabled()
  await win.keyboard.press('Enter')
  await expect(win.locator('.rename-sheet')).toHaveCount(0)
  await expect.poll(async () => (await doc(win)).snapshot.elements[a].label).toBe('Left')
  await win.keyboard.press('ControlOrMeta+z')
  await expect.poll(async () => (await doc(win)).snapshot.elements[a].label).toBe('A')
  expect((await doc(win)).snapshot.canUndo).toBe(false)
  await win.keyboard.press('ControlOrMeta+Shift+z')
  await command(app, 'save')
  expect(readFileSync(join(dir, 'FullSub.dig'), 'utf8')).toBe(parent)

  // The wires in the other circuit are still connected.
  await command(app, 'openPath', join(dir, 'FullSub.dig'))
  await command(app, 'runTests')
  await expect(win.locator('.test-summary')).toBeVisible()
  await expect(win.locator('.test-head.failed, .toast.error')).toHaveCount(0)
  await quit(app)
  rmSync(dir, { recursive: true })
})

test('a tunnel name of another net joins the nets only after a warning', async () => {
  const { app, win } = await launch()
  await command(app, 'openPath', join(EXAMPLES, 'sequential/Counter-D.dig'))
  await expect(win.locator('.elements > g')).not.toHaveCount(0)
  await clickBody(win, await elementIndex(win, 'Tunnel'))
  await win.keyboard.press('n')
  const apply = win.locator('.rename-sheet .primary')
  await expect(win.locator('#dn-rename')).toHaveValue('q_3n')
  await expect(apply).toBeDisabled()
  await win.keyboard.type('q_2n')
  // Enter in the text field only shows the warning.
  await win.keyboard.press('Enter')
  await expect(win.locator('.rename-info .error')).toHaveCount(1)
  await expect(apply).toBeFocused()
  expect((await doc(win)).snapshot.canUndo).toBe(false)
  await win.keyboard.press('Enter')
  await expect.poll(async () => (await doc(win)).snapshot.canUndo).toBe(true)
  await win.keyboard.press('ControlOrMeta+z')
  await expect.poll(async () => (await doc(win)).snapshot.canUndo).toBe(false)
  await expect(win.locator('.rename-sheet')).toHaveCount(0)

  // Undo clears the selection.
  await clickBody(win, await elementIndex(win, 'Tunnel'))
  await win.keyboard.press('n')
  await expect(win.locator('#dn-rename')).toBeFocused()
  await win.keyboard.type('Q3')
  await win.keyboard.press('Enter')
  await expect.poll(async () => (await doc(win)).snapshot.canUndo).toBe(true)
  await win.keyboard.press('n')
  await expect(win.locator('#dn-rename')).toHaveValue('Q3')
  await expect(win.locator('.rename-info')).toContainText('3')

  // A part without a signal gets an explanation.
  await win.keyboard.press('Escape')
  await clickBody(win, await elementIndex(win, 'Testcase'))
  await win.keyboard.press('n')
  await expect(win.locator('.toast')).toHaveCount(1)
  await quit(app)
})

test('auto save does not close the dialog while the user types', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'dn-rename-'))
  copyFileSync(join(EXAMPLES, 'combinatorial', 'HalfAdder.dig'), join(dir, 'HalfAdder.dig'))
  const { app, win } = await launch()
  await command(app, 'openPath', join(dir, 'HalfAdder.dig'))
  await expect(win.locator('.elements > g')).not.toHaveCount(0)
  const tab = win.locator('.tab.active')
  const a = await elementIndex(win, 'In', 'A')
  await clickBody(win, await elementIndex(win, 'And'))
  await win.keyboard.press('r')
  await expect(tab).toHaveClass(/modified/)
  const rotations = async (): Promise<number[]> => (await doc(win)).snapshot.elements.map((e) => (e as unknown as { rot: number }).rot)
  const before = await rotations()
  await clickBody(win, a)
  await win.keyboard.press('n')
  const input = win.locator('#dn-rename')
  await expect(input).toBeFocused()
  // The save comes about one second after the edit, in the middle of the name. An r on the canvas rotates.
  await win.keyboard.type('Reset_xr', { delay: 250 })
  await expect(tab).not.toHaveClass(/modified/)
  await expect(input).toHaveValue('Reset_xr')
  await win.keyboard.press('Enter')
  await expect.poll(async () => (await doc(win)).snapshot.elements[a].label).toBe('Reset_xr')
  expect(await rotations()).toEqual(before)
  await quit(app)
  rmSync(dir, { recursive: true })
})
