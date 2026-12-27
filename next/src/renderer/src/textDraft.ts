import { useLayoutEffect, useRef, useState } from 'react'

/** Sends the text of each mounted field, if the user typed something that is not sent yet. */
const senders = new Set<() => void>()

/**
 * Sends typed text now. A command calls this first, because the field can keep the focus
 * (menu, shortcut) and then does not send its text by itself.
 */
export function sendTypedText(): void {
  for (const send of [...senders]) send()
}

type Draft = { draft: string; setDraft: (text: string) => void; send: () => void; reset: () => void }

/**
 * Keeps typed text local until the user finishes it, so one edit is one undo step.
 * The field calls `send` on Enter and blur. If the field disappears first, for example because
 * the user clicked another tab, the text goes to the part that the field belonged to.
 * Give fields of different parts different React keys, so they do not share a draft.
 */
export function useTextDraft(value: string, onSend: (text: string) => void): Draft {
  const [draft, setText] = useState(value)
  /** Text that is on its way or was refused. It is not sent again until the user changes it. */
  const sent = useRef<string | null>(null)

  const setDraft = (text: string): void => {
    sent.current = null
    setText(text)
  }
  const send = (): void => {
    if (draft === value || draft === sent.current) return
    sent.current = draft
    onSend(draft)
  }

  const latest = useRef(send)
  useLayoutEffect(() => {
    latest.current = send
  })
  useLayoutEffect(() => setDraft(value), [value])
  useLayoutEffect(() => {
    const sendLatest = (): void => latest.current()
    senders.add(sendLatest)
    return () => {
      senders.delete(sendLatest)
      sendLatest()
    }
  }, [])

  return { draft, setDraft, send, reset: () => setDraft(value) }
}
