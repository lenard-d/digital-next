import { expect, test } from '@playwright/test'
import { resolve } from 'node:path'
import { clickElement, command, elementIndex, launch, quit } from './app'

test('inspect a stack word beyond 64K, page back and return to it', async () => {
  const { app, win } = await launch()
  try {
    await command(app, 'openPath', resolve(__dirname, 'fixtures/high-address.dig'))
    await command(app, 'simStart')
    await expect(win.locator('.simbar')).toBeVisible()
    await clickElement(win, await elementIndex(win, 'RAMAsync'))
    const viewer = win.getByRole('dialog')
    const address = viewer.getByRole('textbox')
    await expect(address).toBeFocused()
    const previous = viewer.getByRole('button', { name: /Previous page|Vorherige Seite/ })
    const next = viewer.getByRole('button', { name: /Next page|Nächste Seite/ })
    await expect(previous).toBeDisabled()
    await address.fill('0x1FFFD')
    await address.press('Enter')
    const word = viewer.locator('[aria-current=true]')
    await expect(word).toHaveText('12345678')
    await expect(word).toBeInViewport()
    await expect(next).toBeDisabled()
    for (const invalid of ['', '1fffd!', '20000']) {
      await address.fill(invalid)
      await address.press('Enter')
      await expect(viewer.getByRole('alert')).toBeVisible()
      await expect(word).toHaveText('12345678')
    }
    await previous.click()
    await expect(viewer.getByText('12345678')).toHaveCount(0)
    await next.click()
    await expect(viewer.getByText('12345678')).toBeVisible()
    await address.fill('1ffff')
    await address.press('Enter')
    await expect(word).toHaveText('00000000')
    await address.press('Escape')
    await expect(viewer).toHaveCount(0)
    await expect(win.locator('.simbar')).toBeVisible()

    // The keyboard can page more than once. Escape works after a click in the table and at the last page.
    await clickElement(win, await elementIndex(win, 'RAMAsync'))
    await next.press('Enter')
    await expect(viewer.getByText('00080 – 000ff')).toBeVisible()
    await win.keyboard.press('Enter')
    await expect(viewer.getByText('00100 – 0017f')).toBeVisible()
    await expect(viewer.getByRole('alert')).toHaveCount(0)
    await viewer.locator('td').first().click()
    await win.keyboard.press('Escape')
    await expect(viewer).toHaveCount(0)
    await expect(win.locator('.simbar')).toBeVisible()
    await clickElement(win, await elementIndex(win, 'RAMAsync'))
    await address.fill('1ff00')
    await address.press('Enter')
    await next.press('Enter')
    await expect(next).toBeDisabled()
    await win.keyboard.press('Escape')
    await expect(viewer).toHaveCount(0)
    await expect(win.locator('.simbar')).toBeVisible()
  } finally {
    await quit(app)
  }
})
