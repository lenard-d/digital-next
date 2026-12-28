import { beforeEach, expect, it, vi } from 'vitest'
import { TextDraft } from './textDraft'

let sent: string[]
let answers: ((accepted: boolean) => void)[]
let field: TextDraft

/** A field that shows A. The core answers when the test calls answers[n]. */
beforeEach(() => {
  sent = []
  answers = []
  field = new TextDraft('A')
  field.onSend = (text) => {
    sent.push(text)
    return new Promise((resolve) => answers.push(resolve))
  }
})

function enter(text: string): void {
  field.type(text)
  void field.send()
}

async function answer(n: number, value: string): Promise<void> {
  field.receive(value)
  answers[n](true)
  await vi.waitFor(() => {})
}

it('keeps text that was typed while the core worked on earlier text', async () => {
  enter('B')
  field.type('BC')
  await answer(0, 'B')
  expect(field.text).toBe('BC')
  void field.send()
  expect(sent).toEqual(['B', 'BC'])
})

it('sends the old value again if the user goes back to it before the answer', () => {
  enter('B')
  enter('A')
  expect(sent).toEqual(['B', 'A'])
})

it('does not show an earlier answer while newer text is on its way', async () => {
  enter('B')
  enter('BC')
  await answer(0, 'B')
  expect(field.text).toBe('BC')
  await answer(1, 'BC')
  field.receive('A') // undo
  expect(field.text).toBe('A')
})

it('sends each text once, also when Enter, blur and unmount follow each other', () => {
  enter('B')
  void field.send()
  void field.send()
  expect(sent).toEqual(['B'])
})

it('reports refused text until the user corrects or drops it', async () => {
  enter('bad')
  answers[0](false)
  expect(await field.send()).toBe(false)
  expect(field.text).toBe('bad')
  field.reset()
  expect(await field.send()).toBe(true)
  expect(field.text).toBe('A')
})

it('sends refused text again when the user tries again', async () => {
  enter('bad')
  answers[0](false)
  await vi.waitFor(() => {})
  enter('bad')
  expect(sent).toEqual(['bad', 'bad'])
})

it('a refused choice goes back only if no later choice is on its way, also with the same text', async () => {
  const choose = (text: string): void => {
    field.type(text)
    void field.send(true)
  }
  choose('B')
  choose('A')
  choose('B')
  answers[0](false)
  await vi.waitFor(() => {})
  expect(field.text).toBe('B')
  answers[1](true)
  answers[2](false)
  await vi.waitFor(() => expect(field.text).toBe('A'))
})
