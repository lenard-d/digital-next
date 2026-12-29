import { expect, test } from '@playwright/test'
import { launch, quit } from './app'

test('background mode draws in software from the start', async () => {
  const { app } = await launch()
  // Check the switch: `isHardwareAccelerationEnabled()` is also false after a failed graphics start.
  expect(await app.evaluate(({ app: a }) => a.commandLine.hasSwitch('disable-gpu'))).toBe(true)
  await quit(app)
})
