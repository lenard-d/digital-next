/**
 * Edits that a tab has sent to the core, for circuits and state machines.
 * A close waits for them, because only the answer tells if the tab has unsaved changes.
 */

/** Edits that are not answered yet, with the id of their tab. */
const pendingEdits = new Map<Promise<unknown>, number>()
/** Tabs that are about to close. They take no new edits. */
const closingTabs = new Set<number>()

/** Sends an edit and shows its result. Returns null without sending it if the tab is about to close. */
export async function trackEdit<T>(tabId: number, send: () => Promise<T>): Promise<T | null> {
  if (closingTabs.has(tabId)) return null
  const edit = send()
  pendingEdits.set(edit, tabId)
  try {
    return await edit
  } finally {
    pendingEdits.delete(edit)
  }
}

/**
 * Runs a close after the pending edits of the tabs have finished. `close` must read the tabs
 * again and return false if they stay open. New edits are refused until then.
 */
export async function closeTabs(tabIds: number[], close: () => Promise<boolean>): Promise<boolean> {
  for (const id of tabIds) closingTabs.add(id)
  let closed = false
  try {
    await Promise.allSettled([...pendingEdits].filter(([, id]) => tabIds.includes(id)).map(([edit]) => edit))
    closed = await close()
    return closed
  } finally {
    if (!closed) for (const id of tabIds) closingTabs.delete(id)
  }
}
