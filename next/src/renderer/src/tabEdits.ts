import { sendTypedText } from './textDraft'

/**
 * Edits that a tab has sent to the core, for circuits and state machines.
 * A close waits for them, because only the answer tells if the tab has unsaved changes.
 */

/** A close waits this long for the core, which can be stuck or busy with a long test. */
const CLOSE_WAIT_MS = 3000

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

/** True while the core has not answered an edit of the tab. The tab then counts as unsaved. */
export function hasPendingEdit(tabId: number): boolean {
  return [...pendingEdits.values()].includes(tabId)
}

/** Resolves when the core has answered or refused all edits that the tabs have sent until now. */
export async function editsAnswered(tabIds: number[]): Promise<void> {
  await Promise.allSettled([...pendingEdits].filter(([, id]) => tabIds.includes(id)).map(([edit]) => edit))
}

/** Resolves with the answer of the core, or with undefined if a close should not wait longer. */
export function answerInTime<T>(answer: Promise<T>): Promise<T | undefined> {
  return Promise.race([answer, new Promise<undefined>((resolve) => setTimeout(resolve, CLOSE_WAIT_MS, undefined))])
}

/**
 * Runs a close after the pending edits of the tabs have finished or take too long. `close` must read
 * the tabs again and return false if they stay open. New edits are refused until then.
 */
export async function closeTabs(tabIds: number[], close: () => Promise<boolean>): Promise<boolean> {
  sendTypedText()
  for (const id of tabIds) closingTabs.add(id)
  let closed = false
  try {
    await answerInTime(editsAnswered(tabIds))
    closed = await close()
    return closed
  } finally {
    if (!closed) for (const id of tabIds) closingTabs.delete(id)
  }
}
