import { core, dn } from './api'
import { activeDoc, activeMachine, toast, type MachineTab } from './store'
import { machineTitle } from './fsm/machines'
import type { Fsm } from './protocol'
import { fsmSvg } from './fsm/svg'
import { t } from '../../shared/i18n'

function baseName(file: string | null, ext: string): string {
  const name = (file ?? t('untitled')).split(/[\\/]/).pop()!.replace(/\.dig$/i, '')
  return `${name}.${ext}`
}

/** Exports the circuit as an image with Digital's own exporter, so it looks like the original export. A state machine tab exports its diagram. */
export async function exportImage(kind: 'svg' | 'png' | 'pngLarge'): Promise<void> {
  const m = activeMachine()
  if (m && kind === 'svg') return exportMachine(m)
  const d = activeDoc()
  if (!d) return
  const ext = kind === 'svg' ? 'svg' : 'png'
  const path = (await dn.saveDialog({
    defaultPath: baseName(d.snapshot.file, ext),
    filters: [{ name: ext.toUpperCase(), extensions: [ext] }],
  })) as string | null
  if (!path) return
  await core('export.image', { docId: d.id, path, kind })
  toast(t('exported', path.split(/[\\/]/).pop()!))
}

/** Exports the state diagram as an SVG image for paper. */
async function exportMachine(m: MachineTab): Promise<void> {
  if (!m.fsm.states.length) return toast(t('fsmEmptyTitle'), 'error')
  // A menu command can leave the last edit in the focused field.
  document.querySelector<HTMLInputElement>('.fsm-editor input:focus')?.blur()
  const name = machineTitle(m).replace(/\.fsm$/i, '')
  const path = (await dn.saveDialog({ defaultPath: `${name}.svg`, filters: [{ name: 'SVG', extensions: ['svg'] }] })) as string | null
  if (!path) return
  // Read after queued edits, even if the tab still shows the previous answer.
  const current = await core<Fsm>('fsm.describe', { fsmId: m.fsm.fsmId })
  if (!current.states.length) return toast(t('fsmEmptyTitle'), 'error')
  await core('fsm.export', { path, svg: fsmSvg(current, name) })
  toast(t('exported', path.split(/[\\/]/).pop()!))
}

export async function exportZip(): Promise<void> {
  const d = activeDoc()
  if (!d) return
  const path = (await dn.saveDialog({ defaultPath: baseName(d.snapshot.file, 'zip'), filters: [{ name: 'ZIP', extensions: ['zip'] }] })) as string | null
  if (!path) return
  const name = baseName(d.snapshot.file ?? path.replace(/\.zip$/i, ''), 'dig')
  const { unsaved } = await core<{ unsaved: string[] }>('export.zip', { docId: d.id, path, name })
  if (unsaved.length) return toast(t('exportUnsaved', unsaved.join(', ')), 'error')
  toast(t('exported', path.split(/[\\/]/).pop()!))
}

export async function exportHdl(kind: 'vhdl' | 'verilog'): Promise<void> {
  const d = activeDoc()
  if (!d) return
  const ext = kind === 'vhdl' ? 'vhdl' : 'v'
  const path = (await dn.saveDialog({
    defaultPath: baseName(d.snapshot.file, ext),
    filters: [{ name: kind.toUpperCase(), extensions: [ext] }],
  })) as string | null
  if (!path) return
  await core('export.hdl', { docId: d.id, path, kind })
  toast(t('exported', path.split(/[\\/]/).pop()!))
}
