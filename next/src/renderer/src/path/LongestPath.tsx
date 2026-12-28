import { useEffect } from 'react'
import { create } from 'zustand'
import { t } from '../../../shared/i18n'
import { core } from '../api'
import { isTyping, modalOpen } from '../canvas/Canvas'
import { bodyBox } from '../canvas/geometry'
import type { Snapshot } from '../protocol'
import { onlySaved } from '../sameCircuit'
import { toast, type DocState } from '../store'
import './path.css'

type Step = { element: number; name: string; from: number; to: number }
type Path = {
  /** The signal comes back to its own start. Such a circuit has no longest path. */
  loop?: boolean
  gates?: number
  start?: string
  end?: string
  steps: Step[]
  elements: number[]
  wires: number[]
}

const usePath = create<{ shown: { docId: number; snapshot: Snapshot; path: Path } | null }>(() => ({ shown: null }))
const close = (): void => usePath.setState({ shown: null })

export async function showLongestPath(d: DocState): Promise<void> {
  close()
  const path = await core<Path>('analyse.longestPath', { docId: d.id })
  if (!path.loop && !path.gates) toast(t('pathNone'))
  else if (d.sim) toast(path.loop ? t('pathLoopHint') : gatesText(path.gates!))
  else usePath.setState({ shown: { docId: d.id, snapshot: d.snapshot, path } })
}

const gatesText = (n: number): string => (n === 1 ? t('pathLenResult1') : t('pathLenResult', n))

/** The path of this document. An edit makes it invalid, and the colors of a simulation hide it. */
function useShownPath(doc: DocState): Path | null {
  const shown = usePath((s) => s.shown)
  const own = shown?.docId === doc.id ? shown : null
  const valid = !!own && onlySaved(own.snapshot, doc.snapshot)
  // Not only hidden: the save after an edit would bring it back.
  useEffect(() => {
    if (own && !valid) close()
  }, [own, valid])
  return valid && !doc.sim ? own.path : null
}

/** One line above the circuit: the number of gates and the parts on the way. */
export function PathBar({ doc }: { doc: DocState }): React.JSX.Element | null {
  const path = useShownPath(doc)
  useEffect(() => {
    if (!path) return
    const down = (e: KeyboardEvent): void => {
      if (e.key === 'Escape' && !isTyping(e) && !modalOpen()) close()
    }
    window.addEventListener('keydown', down)
    return () => window.removeEventListener('keydown', down)
  }, [path])
  if (!path) return null
  const names = path.steps.map((s) => s.name)
  if (path.loop) names.push(names[0])
  else names.unshift(path.start ?? '')
  if (path.end) names.push(path.end)
  const way = names.filter((n, i) => n && (n !== names[i - 1] || path.loop)).join(' → ')
  return (
    <div className="simbar path-bar" role="status">
      <strong>{path.loop ? t('pathLoop') : gatesText(path.gates!)}</strong>
      <span className="msg" title={way}>{path.loop ? `${t('pathLoopHint')} ${way}` : way}</span>
      <button type="button" onClick={close} title="Esc">
        {t('close')}
      </button>
    </div>
  )
}

/** Marks the parts and wires of the path. A number is the count of gates up to and including the part. It has the same size at each zoom. */
export function PathMarks({ doc }: { doc: DocState }): React.JSX.Element | null {
  const path = useShownPath(doc)
  if (!path) return null
  const { elements, wires } = doc.snapshot
  const counts = new Map<number, string[]>()
  for (const s of path.steps)
    counts.set(s.element, [...(counts.get(s.element) ?? []), s.from === s.to ? `${s.to}` : `${s.from}–${s.to}`])
  return (
    <g className={`path-marks${path.loop ? ' loop' : ''}`}>
      {path.wires.map((i) => wires[i] && <line key={`w${i}`} x1={wires[i].x1} y1={wires[i].y1} x2={wires[i].x2} y2={wires[i].y2} />)}
      {path.elements.map((i) => {
        if (!elements[i]) return null
        const [x1, y1, x2, y2] = bodyBox(elements[i])
        return <rect key={`e${i}`} x={x1 - 5} y={y1 - 5} width={x2 - x1 + 10} height={y2 - y1 + 10} rx={6} />
      })}
      {!path.loop && [...counts].map(([i, texts]) => {
        if (!elements[i]) return null
        const [x1, y1] = bodyBox(elements[i])
        const text = texts.join(', ')
        const width = Math.max(18, text.length * 8 + 8)
        return (
          <g key={`n${i}`} className="path-count" transform={`translate(${x1 - 5} ${y1 - 5}) scale(${1 / (doc.view?.scale ?? 1)})`}>
            <rect x={-9} y={-9} width={width} height={18} rx={9} />
            <text x={width / 2 - 9} y={0} dy="0.35em">{text}</text>
          </g>
        )
      })}
    </g>
  )
}
