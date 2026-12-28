import { create } from 'zustand'
import { core } from '../api'
import type { Preview, WireInfo } from '../protocol'
import { edit, rememberElement } from '../actions'
import { activeDoc } from '../store'
import type { Pt } from './geometry'

/**
 * A floating item that follows the pointer until the user places it:
 * a new component from the palette, or pasted clipboard content.
 */
export type Floating =
  | { kind: 'element'; name: string; rot: number; preview: Preview; dragging: boolean }
  | { kind: 'paste'; text: string; elements: Preview[]; wires: Omit<WireInfo, 'k'>[] }

type InsertStore = { floating: Floating | null; set: (f: Floating | null) => void }

export const useInsert = create<InsertStore>((set) => ({ floating: null, set: (floating) => set({ floating }) }))

/** Starts placing a component. dragging=true when it comes from a drag out of the palette. */
export async function beginInsert(name: string, dragging = false, rot = 0): Promise<void> {
  const d = activeDoc()
  if (!d) return
  const preview = await core<Preview>('lib.preview', { docId: d.id, name, rot })
  useInsert.getState().set({ kind: 'element', name, rot, preview, dragging })
}

export async function rotateFloating(): Promise<void> {
  const f = useInsert.getState().floating
  if (f?.kind !== 'element') return
  await beginInsert(f.name, f.dragging, (f.rot + 1) % 4)
}

export async function beginPaste(text: string): Promise<boolean> {
  const d = activeDoc()
  if (!d) return false
  const r = await core<{ elements: Preview[]; wires: Omit<WireInfo, 'k'>[] } | null>('doc.pastePreview', { docId: d.id, text })
  if (!r || (r.elements.length === 0 && r.wires.length === 0)) return false
  useInsert.getState().set({ kind: 'paste', text, elements: r.elements, wires: r.wires })
  return true
}

export const cancelFloating = (): void => useInsert.getState().set(null)

/** Inserts the floating item at `o`. With `keep` it stays for the next copy. */
export async function place(o: Pt, keep: boolean): Promise<void> {
  const store = useInsert.getState()
  let f = store.floating
  if (!f) return
  if (f.kind === 'element') {
    if (keep && f.dragging) store.set((f = { ...f, dragging: false }))
    rememberElement(f.name)
    await edit('doc.insertElement', { name: f.name, x: o.x, y: o.y, rot: f.rot }, 'newParts')
    if (keep) return
  } else await edit('doc.paste', { text: f.text, dx: o.x, dy: o.y }, 'newParts')
  // The user can have started another insert since.
  if (useInsert.getState().floating === f) cancelFloating()
}
