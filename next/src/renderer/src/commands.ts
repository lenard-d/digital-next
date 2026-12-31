import { compareCircuit } from './compare/CompareSheet'
import { allCommands, type CommandId } from '../../shared/commands'
import { isPastShown, selectSample } from './panels/values'
import {
  accepted, applySnapshot, edit, extractSubcircuit, tidy,
  closeDoc, copySelection, deleteSelection, newDoc, nudgeSelection, openDialog, openPath, redo, rotateSelection, run,
  revertToOpened, runTests, save, selectAll, copiedParts, settled, simCall, startSim, stopSim, undo,
} from './actions'
import { activeDoc, activeMachine, isOwnFile, toast, useStore, type MachineTab } from './store'
import type { FolderTestFile, LibNode, Snapshot } from './protocol'
import { openSwap } from './canvas/swap'
import { t } from '../../shared/i18n'
import { openRename } from './rename/RenameSheet'
import { beginInsert, beginPaste, rotateFloating, useInsert } from './canvas/insert'
import { core, dn } from './api'
import { sendTypedText } from './textDraft'
import { exportImage, exportHdl, exportZip } from './exporting'
import { GRID } from './canvas/geometry'
import { showLongestPath } from './path/LongestPath'
import { isTyping, modalOpen } from './canvas/Canvas'
import { blockedByNote } from './notes/NoteEditor'
import { closeMachine, machineCall, openMachine, saveMachine } from './fsm/machines'
import { trackEdit } from './tabEdits'
import { setAutoSave } from './shell/autoSave'
import { closeWindow } from './shell/closeWindow'
import { openTableSheet } from './analysis/tableSheet'
import { openCpuCheck } from './cpu/comparison'

const view = (detail: string): void => {
  window.dispatchEvent(new CustomEvent('dn-view', { detail }))
}

let menuCommandsDone = 0

/**
 * Runs a command from the application menu and counts it when its work is done.
 * UI tests wait for this count, so they do not read the state too early.
 */
export function runMenuCommand(id: string, arg?: unknown): void {
  // The dialog owns an unapplied draft. Menu actions must not switch documents or modes.
  if (!blockedByNote()) runCommand(id, arg)
  void settled().then(() => menuCommandsDone++)
}
export const menuCommandsDoneCount = (): number => menuCommandsDone

/** The command palette closes before it runs a command, but it can still be in the document then. */
const sheetOpen = (): boolean =>
  useStore.getState().commandOpen || document.querySelector('[role="dialog"]:not(.command-palette)') !== null

/** Runs a command from the menu, the command palette or a shortcut. */
export function runCommand(id: CommandId | string, arg?: unknown): void {
  // Undo and redo in a text field change only the text, so it stays open.
  if (!((id === 'undo' || id === 'redo') && editingText())) void sendTypedText()
  const st = useStore.getState()
  const d = activeDoc()
  if (st.analysisOpen && (id === 'undo' || id === 'redo')) {
    if (editingText()) return void dn.editText(id)
    return void window.dispatchEvent(new CustomEvent('dn-table-history', { detail: id }))
  }
  // Context menu items carry an argument after a colon.
  if (id.startsWith('openPath:')) return run(openPath(id.slice(9)))
  if (id.startsWith('help:')) return st.set({ helpFor: id.slice(5) })
  if (id.startsWith('tableExport:')) return void window.dispatchEvent(new CustomEvent('dn-table-export', { detail: id.slice(12) }))
  // The tab behind an open sheet would close, and the sheet would stay.
  if (id === 'closeTab' && st.activeId !== null && sheetOpen()) return
  const m = activeMachine()
  if (m && runMachineCommand(id, m)) return
  switch (id) {
    case 'new': return run(newDoc())
    case 'open': return run(openDialog())
    case 'openPath': return run(openPath(String(arg)))
    case 'save': return void run(save())
    case 'saveAs': return void run(save(d, true))
    case 'autoSave': return run(setAutoSave(!st.autoSave))
    case 'compareOpened':
    case 'compareFile':
      if (d && !d.sim) run(compareCircuit(d, id))
      return
    case 'revertToOpened': return run(revertToOpened())
    case 'closeTab':
      // ⌘W on an empty window closes the window, as in other Mac apps.
      if (!d) return run(closeWindow())
      return run(closeDoc())
    case 'exportSvg': return run(exportImage('svg'))
    case 'exportPng': return run(exportImage('png'))
    case 'exportPngLarge': return run(exportImage('pngLarge'))
    case 'exportVhdl': return run(exportHdl('vhdl'))
    case 'exportVerilog': return run(exportHdl('verilog'))
    case 'exportZip': return run(exportZip())
    case 'svgSettings': return void dn.openSettings('svg')
    case 'gifStart':
      if (!d?.sim) return
      return run(
        (async () => {
          const p = (await dn.saveDialog({ defaultPath: (d.snapshot.file ?? t('untitled')).replace(/\.dig$/i, '') + '.gif', filters: [{ name: 'GIF', extensions: ['gif'] }] })) as string | null
          if (p) await simCall('sim.gifStart', { path: p })
        })(),
      )
    case 'gifStop':
      if (!d?.sim) return
      return run(simCall('sim.gifStop').then((r) => r && toast(t('gifSaved', (r as { frames: number }).frames))))
    case 'reloadLibrary':
      if (!d) return
      return run(core<LibNode>('lib.reload', { docId: d.id }).then((library) => st.setDoc(d.id, () => ({ library }))))
    case 'runFolderTests':
      return run(
        (async () => {
          const r = (await dn.openDialog({ directory: true })) as string[]
          if (!r[0]) return
          const asked = { folder: r[0], files: null }
          st.set({ folderTests: asked })
          const res = await core<{ files: FolderTestFile[] }>('test.folder', { folder: r[0] })
          // The user can have closed the sheet or started another folder.
          if (useStore.getState().folderTests === asked) st.set({ folderTests: { folder: r[0], files: res.files } })
        })(),
      )
    case 'undo':
      if (editingText()) return void dn.editText('undo')
      return run(undo())
    case 'redo':
      if (editingText()) return void dn.editText('redo')
      return run(redo())
    case 'cut': return run(copySelection(true))
    case 'copy': return run(copySelection())
    case 'paste':
      return run(
        (async () => {
          const text = (await dn.readClipboard()) as string
          if (text) await beginPaste(text)
        })(),
      )
    case 'duplicate':
      return run(
        (async () => {
          if (!d || (d.selection.elements.length === 0 && d.selection.wires.length === 0)) return
          const copy = await copiedParts(d)
          if (copy?.text) await beginPaste(copy.text)
        })(),
      )
    case 'swapPart': return run(openSwap())
    case 'delete': return run(deleteSelection())
    case 'selectAll': return selectAll()
    case 'extract':
      if (!d) return
      if (d.sim) return toast(t('editLocked'))
      if (!d.snapshot.file) return toast(t('extractSave'))
      if (!isOwnFile(d.snapshot.file)) return toast(t('extractExample'))
      if (!d.selection.elements.length) return toast(t('extractSelect'))
      return st.set({
        prompt: {
          title: t('extract'),
          label: t('extractName'),
          value: '',
          onSubmit: (name) => accepted(extractSubcircuit(d, name)),
        },
      })
    case 'tidy':
      if (!d || d.sim || d.snapshot.locked) return
      return run(tidy(d))
    case 'rotate':
      if (useInsert.getState().floating) return run(rotateFloating())
      return run(rotateSelection())
    case 'find':
    case 'commandPalette':
      return st.set({ commandOpen: true })
    case 'renameSignal': return run(openRename())
    case 'circuitSettings':
      if (d) st.setDoc(d.id, () => ({ selection: { elements: [], wires: [] } }))
      return st.set({ inspectorOpen: true })
    case 'zoomIn':
    case 'zoomOut':
    case 'fit':
    case 'actualSize':
      return view(id)
    case 'togglePalette': return st.set({ paletteOpen: !st.paletteOpen })
    case 'toggleInspector': return st.set({ inspectorOpen: !st.inspectorOpen })
    case 'togglePanel': return st.set({ panelOpen: !st.panelOpen })
    case 'presentation': return st.set({ presentation: !st.presentation })
    case 'simStart': return run(startSim(false))
    case 'simMicro': return run(startSim(true))
    case 'simStop': return run(stopSim())
    case 'simStep': return void run(simCall('sim.step'))
    case 'simRunToBreak': return void run(simCall('sim.runToBreak'))
    case 'simClock': return void run(simCall('sim.clock'))
    case 'runTests': return run(runTests())
    case 'compareCpu': return openCpuCheck()
    case 'values': return st.set({ panelOpen: true, panelTab: 'values' })
    case 'graph': return st.set({ panelOpen: true, panelTab: 'values' })
    case 'truthTable': return d && run(openTableSheet('circuit'))
    case 'expression': return run(openTableSheet('expression'))
    case 'stats': return st.set({ statsOpen: true })
    case 'labelPins': return void run(edit('edit.labelPins', {}))
    case 'addPrefix':
      return st.set({
        prompt: {
          title: t('prefixTitle'),
          label: t('prefixLabel'),
          value: '',
          // With the circuit from when the sheet opened, because the part numbers belong to it.
          onSubmit: (prefix) => void run(edit('edit.prefix', { prefix, add: true, elements: d?.selection.elements ?? [] }, undefined, d)),
        },
      })
    case 'removePrefix': return void run(edit('edit.prefix', { add: false, elements: d?.selection.elements ?? [] }))
    case 'removePinNumbers': return void run(edit('edit.removePinNumbers', {}))
    case 'restoreFuses': return void run(edit('edit.restoreFuses', {}))
    case 'pinWizard': return st.set({ pinWizard: { next: 1 } })
    case 'powerSupply':
      if (!d) return
      return run(core<{ text: string }>('edit.powerSupply', { docId: d.id }).then((r) => beginPaste(r.text)))
    case 'orderInputs': return st.set({ orderKind: 'inputs' })
    case 'orderOutputs': return st.set({ orderKind: 'outputs' })
    case 'orderMeasurements': return st.set({ orderKind: 'measurements' })
    case 'inputsToDefault':
      if (!d?.sim) return
      return run(
        trackEdit(d.id, async () => {
          const s = await core<Snapshot>('sim.inputsToDefault', { docId: d.id })
          st.setDoc(d.id, () => ({ sim: null }))
          applySnapshot(s)
          toast(t('inputsDefaultDone'))
        }),
      )
    case 'fixtureRow':
      if (!d?.sim) return
      return run(core<{ rows: number }>('sim.fixtureRow', { docId: d.id }).then((r) => st.set({ fixtureRows: r.rows })))
    case 'fixtureDone':
      if (!d?.sim) return
      return run(
        (async () => {
          const r = await core<{ text: string }>('sim.fixtureDone', { docId: d.id })
          st.set({ fixtureRows: 0 })
          await stopSim(d.id)
          await beginPaste(r.text)
        })(),
      )
    case 'pathLen':
      if (!d) return
      return run(showLongestPath(d))
    case 'speedTest':
      if (!d) return
      return run(core<{ value: number }>('analyse.speed', { docId: d.id }).then((r) => toast(t('speedResult', (r.value / 1000).toFixed(1)))))
    case 'fsm': return run(openMachine(null))
    case 'tableEditor': return run(openTableSheet('new'))
    case 'openClassic':
      if (!d) return
      return run(core('classic.open', { mode: 'main', ...(d.snapshot.file ? { path: d.snapshot.file } : {}) }).then(() => toast(t('classicOpened'))))
    case 'shortcuts': return st.set({ shortcutsOpen: true })
    case 'componentHelp': return st.set({ helpFor: '' })
    case 'manual':
      return run(dn.openManual(st.language).then((ok: boolean) => !ok && toast(t('manualMissing'), 'error')))
    case 'welcome': return st.set({ activeId: null })
    case 'nextTab': return switchTab(1)
    case 'previousTab': return switchTab(-1)
    case 'settings': return void dn.openSettings('general')
    case 'about': return st.set({ shortcutsOpen: true })
  }
}

/** Activates the tab next to the active one. The ends wrap around, as in browsers. */
function switchTab(step: 1 | -1): void {
  const { tabOrder, activeId, set } = useStore.getState()
  if (!tabOrder.length) return
  const i = activeId === null ? -1 : tabOrder.indexOf(activeId)
  const from = i < 0 ? (step > 0 ? -1 : 0) : i
  set({ activeId: tabOrder[(from + step + tabOrder.length) % tabOrder.length] })
}

/** File and edit commands while a state machine tab is active. Returns false for commands it leaves to the app. */
function runMachineCommand(id: string, m: MachineTab): boolean {
  switch (id) {
    case 'save':
      run(saveMachine(m))
      return true
    case 'saveAs':
      run(saveMachine(m, true))
      return true
    case 'closeTab':
      run(closeMachine(m))
      return true
    case 'fit':
      useStore.getState().setMachine(m.id, () => ({ fit: true }))
      return true
    case 'revertToOpened':
      if (m.fsm.canRevert)
        run(machineCall(m, 'fsm.revert').then(() => toast(t('reverted'))))
      return true
    case 'undo':
    case 'redo':
      if (editingText()) void dn.editText(id)
      else run(machineCall(m, id === 'undo' ? 'fsm.undo' : 'fsm.redo'))
      return true
    default:
      return false
  }
}

function editingText(): boolean {
  const a = document.activeElement as HTMLElement | null
  return !!a && (a.tagName === 'INPUT' || a.tagName === 'TEXTAREA' || a.isContentEditable)
}

const TEXT_COMMANDS: Record<string, 'undo' | 'redo' | 'cut' | 'copy' | 'paste' | 'selectAll'> = {
  undo: 'undo', redo: 'redo', cut: 'cut', copy: 'copy', paste: 'paste', selectAll: 'selectAll',
}
const isMac = navigator.platform.toLowerCase().includes('mac')

/** Finds the command whose ⌘/Ctrl accelerator matches the key event. */
export function commandForKey(e: KeyboardEvent): string | null {
  for (const c of allCommands()) {
    if (!c.accelerator || !c.accelerator.includes('CmdOrCtrl')) continue
    if (matches(c.accelerator, e)) return c.id
  }
  return null
}

function matches(acc: string, e: KeyboardEvent): boolean {
  const parts = acc.split('+')
  const key = parts.pop()!
  const mod = isMac ? e.metaKey : e.ctrlKey
  if (parts.includes('CmdOrCtrl') !== mod) return false
  if (parts.includes('Shift') !== e.shiftKey && key !== 'Plus') return false
  if (parts.includes('Alt') !== e.altKey) return false
  const k = e.key.toLowerCase()
  const code = e.code
  switch (key) {
    case 'Plus': return k === '+' || k === '=' || code === 'NumpadAdd' || code === 'BracketRight'
    case '-': return k === '-' || code === 'Minus' || code === 'NumpadSubtract' || code === 'Slash'
    case '/': return k === '/' || code === 'Slash' || (k === '7' && e.shiftKey)
    case 'Left': return e.key === 'ArrowLeft'
    case 'Right': return e.key === 'ArrowRight'
    default:
      if (/^[0-9]$/.test(key)) return code === `Digit${key}`
      return code === `Key${key.toUpperCase()}` || k === key.toLowerCase()
  }
}

/**
 * Single-key shortcuts. They are handled here and not by the menu,
 * so typing the same letters in a text field works.
 */
export function installShortcuts(): () => void {
  const down = (e: KeyboardEvent): void => {
    if (e.defaultPrevented) return
    if ((e.metaKey || e.ctrlKey) && e.altKey && /^Digit[1-9]$/.test(e.code)) {
      const d = activeDoc()
      if (d?.view && !d.sim) {
        e.preventDefault()
        const i = Number(e.code.slice(5))
        run(edit('view.set', { index: i, ...d.view }).then(() => toast(t('viewStored', i))))
      }
      return
    }
    if (e.metaKey || e.ctrlKey) {
      const id = commandForKey(e)
      if (!id) return
      e.preventDefault()
      // In a text field, the text editing keys edit the text.
      if (isTyping(e) && TEXT_COMMANDS[id]) void dn.editText(TEXT_COMMANDS[id])
      else runCommand(id)
      return
    }
    if (isTyping(e) || modalOpen()) return
    const d = activeDoc()
    if (!d) return
    const sim = !!d.sim
    if (useStore.getState().commandOpen) return
    const key = e.key.toLowerCase()
    // While a past step is shown, Escape returns to the present and does not stop the simulation.
    if (e.key === 'Escape' && isPastShown(d)) {
      selectSample(d.id, null)
      e.preventDefault()
      return
    }
    if (sim) {
      if (key === 'c') runCommand('simClock')
      else if (key === 'v') runCommand('simStep')
      else if (key === 'b') runCommand('simRunToBreak')
      else if (e.key === 'Escape') runCommand('simStop')
      else return
      e.preventDefault()
      return
    }
    if (/^[1-9]$/.test(e.key) && !e.altKey) {
      run(recallView(d.id, Number(e.key)))
      e.preventDefault()
      return
    }
    if (e.key === 'Backspace' || e.key === 'Delete') runCommand('delete')
    else if ((key === 'n' || key === 'f2') && !e.repeat) runCommand('renameSignal')
    else if (key === 'r' && !e.repeat) runCommand('rotate')
    else if (key === 'x' && !e.repeat) runCommand('swapPart')
    else if (key === 'l') {
      const last = useStore.getState().recentElements[0]
      if (last) run(beginInsert(last))
    } else if (e.key.startsWith('Arrow')) {
      const step = e.shiftKey ? GRID * 5 : GRID
      const dx = e.key === 'ArrowLeft' ? -step : e.key === 'ArrowRight' ? step : 0
      const dy = e.key === 'ArrowUp' ? -step : e.key === 'ArrowDown' ? step : 0
      run(nudgeSelection(dx, dy))
    } else if (e.key === 'Escape') {
      if (d.selection.elements.length || d.selection.wires.length) useStore.getState().setDoc(d.id, () => ({ selection: { elements: [], wires: [] } }))
      else return
    } else return
    e.preventDefault()
  }
  window.addEventListener('keydown', down)
  return () => window.removeEventListener('keydown', down)
}

/** Jumps to a view stored with ⌥⌘digit (Digital stores these in the circuit file). */
async function recallView(docId: number, i: number): Promise<void> {
  const r = await core<{ views: ({ scale: number; x: number; y: number } | null)[] }>('view.get', { docId })
  const v = r.views[i]
  if (v) useStore.getState().setDoc(docId, () => ({ view: v }))
}
