import { closeAll } from '../actions'
import { confirmCloseTable } from '../analysis/tableSheet'
import { dn } from '../api'

/** Closes the window after the questions about unsaved changes. The user can cancel. */
export async function closeWindow(): Promise<void> {
  if ((await confirmCloseTable()) && (await closeAll())) await dn.closeOk()
  else await dn.closeCancelled()
}
