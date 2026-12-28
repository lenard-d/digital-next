import { create } from 'zustand'
import { edit } from '../actions'
import { core } from '../api'
import { activeDoc, toast, useStore } from '../store'
import type { LibNode, Snapshot } from '../protocol'
import { onlySaved } from '../sameCircuit'
import { t } from '../../../shared/i18n'

/** A part that can take the place of the selected parts. Pins and settings are names. */
export type SwapOption = {
  name: string
  label: string
  /** 0: the new part keeps the number of the old one. */
  selectorBits: number
  icon: LibNode['icon']
  /** False if there is no room to keep the wires connected. */
  fits: boolean
  loose: string[]
  looseWires: number[]
  open: string[]
  lost: string[]
  /** Labels that tests and circuits with this circuit as a part can no longer use. */
  lostInputs: string[]
  lostOutputs: string[]
}

export type Swap = { docId: number; snapshot: Snapshot; elements: number[]; label: string; options: SwapOption[] }

export const useSwap = create<{ swap: Swap | null }>(() => ({ swap: null }))

export function closeSwap(): void {
  useSwap.setState({ swap: null })
  window.dispatchEvent(new CustomEvent('dn-view', { detail: 'focusCanvas' }))
}

/** Shows the parts that fit in the place of the selected ones, or says why there are none. */
export async function openSwap(): Promise<void> {
  const d = activeDoc()
  if (!d) return
  if (d.sim) return toast(t('editLocked'))
  const { elements } = d.selection
  if (elements.length === 0 || d.snapshot.locked) return toast(t('swapSelect'))
  if (!sameType(elements.map((i) => d.snapshot.elements[i]))) return toast(t('swapMixed'))
  const { snapshot } = d
  const r = await core<Pick<Swap, 'label' | 'options'>>('swap.options', { docId: d.id, elements })
  const now = activeDoc()
  // The user went on while the core was busy.
  if (now?.id !== d.id || !onlySaved(snapshot, now.snapshot) || !sameItems(now.selection.elements, elements) || now.sim) return
  if (r.options.length === 0) return toast(t('swapNone', r.label))
  useSwap.setState({ swap: { docId: d.id, snapshot, elements, ...r } })
}

export async function applySwap(s: Swap, o: SwapOption): Promise<void> {
  closeSwap()
  if (useStore.getState().activeId !== s.docId) return
  await edit('swap.apply', { elements: s.elements, name: o.name, selectorBits: o.selectorBits, label: t('swapUndo') }, { elements: s.elements, wires: [] })
}

let swappable: Promise<{ names: string[] }> | undefined

/** True if there are other parts for the given ones. */
export async function canSwap(parts: { name: string }[]): Promise<boolean> {
  if (parts.length === 0 || !sameType(parts)) return false
  swappable ??= core<{ names: string[] }>('swap.names')
  return (await swappable).names.includes(parts[0].name)
}

const sameItems = (a: number[], b: number[]): boolean => String(a) === String(b)

const sameType = (parts: { name: string }[]): boolean => parts.every((p) => p.name === parts[0].name)
