import { expect, test } from '@playwright/test'
import { copyFileSync, existsSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, quit } from './app'

test('load ROM data, reject invalid files, save and undo one load', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'dn-rom-'))
  const circuit = join(dir, 'Palette.dig')
  copyFileSync(resolve(__dirname, '../../src/main/dig/processor/VGA/Palette.dig'), circuit)
  const hex = join(dir, 'colors.hex')
  const bin = join(dir, 'colors.bin')
  const saved = join(dir, 'saved.hex')
  writeFileSync(hex, 'v2.0 raw\nff0000 00ff00 0000ff\n')
  writeFileSync(bin, Buffer.from([0x12, 0x34, 0x56]))
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', circuit)
    await clickElement(win, await elementIndex(win, 'ROM'))
    // Replace only the operating system file choices.
    await app.evaluate(({ dialog }, files) => {
      dialog.showOpenDialog = async () => ({ canceled: false, filePaths: [files.open.shift()!] })
      dialog.showSaveDialog = async () => ({ canceled: false, filePath: files.saved })
    }, { open: [hex, hex, bin, bin], saved })

    const inspector = win.locator('.inspector')
    const data = inspector.locator('#attr-Data')
    const load = inspector.getByRole('button', { name: /^(Load|Laden)/ })
    await load.press('Enter')
    await expect(data).toHaveValue('ff0000 ff00 ff')
    writeFileSync(hex, 'v2.0 raw\n17*1\n')
    await load.click()
    await expect(inspector.getByRole('alert')).toBeVisible()
    await expect(data).toHaveValue('ff0000 ff00 ff')
    await load.click()
    await inspector.getByRole('button', { name: /High byte|Höchstes Byte/ }).press('Escape')
    await expect(data).toHaveValue('ff0000 ff00 ff')
    await load.click()
    await inspector.getByRole('button', { name: /High byte|Höchstes Byte/ }).click()
    await expect(data).toHaveValue('123456')
    await inspector.getByRole('button', { name: /^(Save|Sichern)/ }).click()
    await expect.poll(() => existsSync(saved)).toBe(true)
    expect(readFileSync(saved, 'utf8').trim().split(/\s+/)).toEqual(['v2.0', 'raw', '123456'])
    await command(app, 'undo')
    await clickElement(win, await elementIndex(win, 'ROM'))
    await expect(data).toHaveValue('ff0000 ff00 ff')
    await data.fill('aabbcc 112233')
    await inspector.getByRole('button', { name: /^(Save|Sichern)/ }).click()
    await expect.poll(() => readFileSync(saved, 'utf8').trim().split(/\s+/)).toEqual(['v2.0', 'raw', 'aabbcc', '112233'])
    await data.fill('10000000000000000')
    await inspector.getByRole('button', { name: /^(Save|Sichern)/ }).click()
    await expect(inspector.getByRole('alert')).toBeVisible()
    expect(readFileSync(saved, 'utf8').trim().split(/\s+/)).toEqual(['v2.0', 'raw', 'aabbcc', '112233'])
  } finally {
    await quit(app)
  }
})
