import { expect, test } from '@playwright/test'
import { copyFileSync, mkdtempSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { command, launch, quit } from './app'

/** A single cycle CPU whose `sub` adds. RiscvCpu in the Java tests builds it. */
const FAULTY = resolve(__dirname, 'fixtures/cpu-sub-adds.dig')
const TRACE = `RV32I trace 1
word 00000000 00500093
word 00000004 0000006f
step 00000000 00500093 x1=00000006 | addi x1, x0, 5
step 00000004 0000006f | jal x0, 0x4
end loop
`

test('compares a CPU with a correct one and shows the first difference in the simulation', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'dn-cpu-'))
  const file = join(dir, 'CPU.dig')
  copyFileSync(FAULTY, file)
  const { app, win } = await launch()
  await command(app, 'autoSave')
  await command(app, 'openPath', file)
  await command(app, 'compareCpu')
  const panel = win.locator('.cpu-check')
  const program = panel.getByRole('combobox', { name: 'Program', exact: true })
  await expect(panel.getByLabel('Registers')).toHaveValue('/RegisterFile:Registers')

  await panel.getByRole('button', { name: 'Compare' }).click()
  await expect(panel.locator('.cpu-sentence')).toHaveText('After instruction 5, sub x5, x1, x2: x5 should be 8, your CPU has 2.')

  await panel.getByRole('button', { name: 'Show in Simulation' }).click()
  await expect(win.locator('.simbar')).toBeVisible()
  await expect(panel).toContainText('Place: Register File “Registers”. Correct: x5 = 8, your CPU: 2. Clock change: 9.')
  const mark = win.locator('.selection rect')
  await expect(mark).toHaveCount(1)
  const seen = (await mark.boundingBox())!
  const canvas = (await win.locator('.canvas').boundingBox())!
  expect(seen.width).toBeGreaterThan(40)
  expect(Math.abs(seen.x + seen.width / 2 - canvas.x - canvas.width / 2)).toBeLessThan(40)
  expect(Math.abs(seen.y + seen.height / 2 - canvas.y - canvas.height / 2)).toBeLessThan(40)
  // A traced signal has the same marks, so the part must not look like one of its steps.
  const place = await mark.getAttribute('x')
  const signal = win.locator('.wire-trace')
  await signal.locator('input').fill('1')
  await signal.getByRole('button', { name: 'Trace signal' }).click()
  await expect(signal.locator('li').first()).toBeVisible()
  await expect(win.locator(`.selection rect[x="${place}"]`)).toHaveCount(0)
  await signal.getByRole('button', { name: 'Close' }).click()
  await expect(mark).toHaveCount(1)
  await command(app, 'simClock')
  await expect(mark).toHaveCount(0)
  await command(app, 'simStop')

  await panel.getByRole('button', { name: 'Show in Simulation' }).click()
  await expect(mark).toHaveCount(1)
  await win.mouse.click(canvas.x + 5, canvas.y + 5)
  await expect(mark).toHaveCount(0)
  await expect(panel.locator('.cpu-sentence')).toBeVisible()
  await expect(panel.getByRole('button', { name: 'Compare' })).toBeDisabled()
  await command(app, 'simStop')

  await program.selectOption('loop')
  await panel.getByRole('button', { name: 'Compare' }).click()
  await expect(panel.locator('.cpu-sentence.ok')).toContainText('87 instructions')

  // A choice is an edit, so the old result no longer counts.
  await panel.getByLabel('Data memory').selectOption('')
  await expect(panel.getByLabel('Data memory')).toHaveValue('')
  await expect(win.locator('.cpu-check.stale')).toBeVisible()
  await panel.getByRole('button', { name: 'Compare' }).click()
  await expect(panel).toContainText('The data memory was not compared.')

  const trace = join(dir, 'own.trace')
  writeFileSync(trace, TRACE)
  await app.evaluate(({ dialog }, path) => {
    dialog.showOpenDialog = (async () => ({ canceled: false, filePaths: [path] })) as typeof dialog.showOpenDialog
  }, trace)
  await program.selectOption('open')
  await expect(program).toHaveValue('file')
  await panel.getByRole('button', { name: 'Compare' }).click()
  await expect(panel.locator('.cpu-sentence')).toHaveText('After instruction 1, addi x1, x0, 5: x1 should be 6, your CPU has 5.')
  await quit(app)
})
