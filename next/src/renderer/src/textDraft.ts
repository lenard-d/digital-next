import { useLayoutEffect, useReducer, useState } from 'react'
import { activeTabCloses, useStore } from './store'

/** False if the text was refused. A promise if the core has to answer first. */
export type Accepted = boolean | Promise<boolean>

/** The drafts of all mounted fields. */
const drafts = new Set<TextDraft>()

/**
 * Sends typed text now. A command calls this first, because the field can keep the focus
 * (menu, shortcut) and then does not send its text by itself.
 * Resolves to false if a field shows text that was refused.
 */
export async function sendTypedText(): Promise<boolean> {
  const accepted = await Promise.all([...drafts].map((d) => d.send()))
  return !accepted.includes(false)
}

/** The text in a field. Newer typed text always wins over an answer of the core that comes later. */
export class TextDraft {
  text: string
  /** Set by the field on each render, so the text goes to the part that the field shows. */
  onSend: (text: string) => Accepted = () => true
  /** True if the user typed since the last send. */
  private typed = false
  /** Text sent last, until the core shows it as its value. */
  private sent: string | null = null
  /** The request sent last, until it is answered. */
  private request: Promise<boolean> | null = null
  private accepted: Accepted = true

  constructor(
    private value: string,
    private readonly changed: () => void = () => {},
  ) {
    this.text = value
  }

  /** Call when the field appears, and the returned function when it disappears. */
  mount(): () => void {
    drafts.add(this)
    return () => {
      drafts.delete(this)
      void this.send()
    }
  }

  /** True while the tab of the field is about to close. The close has already sent the text, so newer text would be lost. */
  get readOnly(): boolean {
    return activeTabCloses(useStore.getState())
  }

  type(text: string): void {
    if (this.readOnly) return
    this.typed = true
    this.text = text
    this.changed()
  }

  /** Drops the typed text. */
  reset(): void {
    this.typed = false
    this.accepted = true
    this.text = this.value
    this.changed()
  }

  /** The core has a new value. It is shown unless the user has newer text. */
  receive(value: string): void {
    if (value === this.value) return
    this.value = value
    if (value === this.sent || !this.request) this.sent = null
    if (!this.typed && this.sent === null) this.reset()
  }

  /**
   * Sends typed text once. Returns if the text in the field was accepted.
   * Refused text stays in the field for the user to correct, or goes back with `dropRefused`.
   */
  send(dropRefused = false): Accepted {
    if (this.typed) {
      this.typed = false
      // The core may still work on an earlier text, so going back to the old value is a change, too.
      if (this.text !== (this.sent ?? this.value)) this.submit(dropRefused)
    }
    return this.accepted
  }

  private submit(dropRefused: boolean): void {
    this.sent = this.text
    const answer = Promise.resolve(this.onSend(this.text))
    this.accepted = answer
    this.request = answer
    void answer.then((ok) => {
      if (this.request !== answer) return // a newer text is on its way
      this.request = null
      if (ok) return
      this.sent = null // the same text can be sent again
      if (dropRefused) this.reset()
    })
  }
}

/**
 * Keeps typed text local until the user finishes it, so one edit is one undo step.
 * The field calls `send` on Enter and blur. If the field disappears first, for example because
 * the user clicked another tab, the text goes to the part that the field belonged to.
 * Give fields of different parts different React keys, so they do not share a draft.
 */
export function useTextDraft(value: string, onSend: (text: string) => Accepted): TextDraft {
  const [, render] = useReducer((n: number) => n + 1, 0)
  const [draft] = useState(() => new TextDraft(value, render))
  useStore(activeTabCloses) // draws the field again when it becomes read-only
  useLayoutEffect(() => {
    draft.onSend = onSend
  })
  useLayoutEffect(() => draft.receive(value), [value])
  useLayoutEffect(() => draft.mount(), [])
  return draft
}
