import { memo, useEffect, useRef, useState } from 'react'
import { create } from 'zustand'
import { t } from '../../../shared/i18n'
import { core, dn } from '../api'
import { circuitBox } from '../canvas/geometry'
import type { Box, ElementInfo, WireInfo } from '../protocol'
import { toast, useStore, type DocState } from '../store'
import { compare, type Detail, type Difference } from './diff'
import './compare.css'

type Drawing = { elements: (ElementInfo & { values: Record<string, unknown> })[]; wires: WireInfo[] }
type Pair = { before: Drawing; after: Drawing }
type Answer = Pair & { names: Record<string, string>; incomplete: boolean }
type Result = Answer & { title: string; changes: Difference[] }
const useComparison = create<{ result: Result | null }>(() => ({ result: null }))
const close = (): void => useComparison.setState({ result: null })
const symbols = { diffAdded: '+', diffRemoved: '−', diffChanged: 'Δ', diffMoved: '↔' }

export async function compareCircuit(doc: DocState, mode: 'compareOpened' | 'compareFile'): Promise<void> {
  let path: string | undefined
  if (mode === 'compareFile') {
    const paths: string[] = await dn.openDialog({ filters: [{ name: 'Digital', extensions: ['dig'] }] })
    if (!paths.length) return
    path = paths[0]
  } else if (!doc.snapshot.canRevert) {
    toast(t('diffNoOpened'))
    return
  }
  const pair = await core<Answer>('doc.compare', { docId: doc.id, path })
  if (useStore.getState().activeId !== doc.id) return // the user went on to another tab
  const title = path?.split(/[\\/]/).pop() ?? t('diffBaseline')
  useComparison.setState({ result: { ...pair, title, changes: compare(pair.before, pair.after) } })
}

function bounds(drawing: Drawing, item: NonNullable<Difference['before']>): Box {
  if (item.type === 'part') return drawing.elements[item.index].tbox
  const { x1, y1, x2, y2 } = drawing.wires[item.index]
  return [Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2), Math.max(y1, y2)]
}

const DrawingLayer = memo(function DrawingLayer({ drawing }: { drawing: Drawing }) {
  const fragments = new Map<string, string>()
  return [...drawing.wires, ...drawing.elements].map((item, index) => {
    if (item.svg) fragments.set(item.k, item.svg)
    return <g key={index} dangerouslySetInnerHTML={{ __html: fragments.get(item.k) ?? '' }} />
  })
})

function Diagram({ result, side, focus }: { result: Result; side: keyof Pair; focus?: Difference }) {
  const drawing = result[side]
  const item = focus?.[side]
  const box = item ? bounds(drawing, item) : circuitBox(drawing.elements, drawing.wires)
  const [x, y, right, bottom] = box ?? [0, 0, 0, 0]
  const pad = item ? 100 : 40
  return <section>
    <h3>{side === 'before' ? result.title : t('diffCurrent')}</h3>
    <svg className="drawing" aria-hidden="true" viewBox={`${x - pad} ${y - pad} ${right - x + 2 * pad} ${bottom - y + 2 * pad}`}>
      <DrawingLayer drawing={drawing} />
      {result.changes.map((change, i) => {
        const part = change[side]
        if (!part || (focus && focus !== change)) return null
        const [a, b, c, d] = bounds(drawing, part)
        return <g key={i} className={change.kind}>
          {part.type === 'wire' ? <line {...wireCoords(drawing.wires[part.index])} /> :
            <rect x={a - 5} y={b - 5} width={c - a + 10} height={d - b + 10} rx={4} />}
          <text x={a} y={b - 16}>{symbols[change.kind]}</text>
        </g>
      })}
    </svg>
  </section>
}

/** Long values, for example a test table, do not fit into the list. */
const isLong = (value = ''): boolean => value.length > 60 || value.includes('\n')

function detailText({ key, before, after }: Detail, names: Record<string, string>): string {
  if (key === undefined) return [before, after].filter((pos) => pos !== undefined).map((pos) => `(${pos})`).join(' → ')
  const name = names[key] ?? key
  return isLong(before) || isLong(after) ? `${name}: ${t('diffLongValue')}` : `${name}: ${before || '∅'} → ${after || '∅'}`
}

function wireCoords({ x1, x2, y1, y2 }: WireInfo) {
  return { x1, x2, y1, y2 }
}

export function CompareSheet() {
  const result = useComparison(s => s.result)
  const dialog = useRef<HTMLDialogElement>(null)
  const [chosen, setFocus] = useState<Difference>()
  // A new comparison can replace the result while the sheet is open. A difference of the old one does not exist in it.
  const focus = chosen && result?.changes.includes(chosen) ? chosen : undefined
  useEffect(() => {
    if (result) dialog.current?.showModal()
  }, [result])
  if (!result) return null
  return <dialog role="dialog" ref={dialog} className="sheet comparison" aria-label={t('compareTitle')} onCancel={close}>
    <header>
      <h2>{t('compareTitle')} ({result.changes.length})</h2>
      <span className="spacer" />
      <button onClick={() => setFocus(undefined)} disabled={!focus}>{t('diffOverview')}</button>
      <button autoFocus onClick={close}>{t('close')}</button>
    </header>
    <div className="compare-body">
      <div className="compare-list">
        {!result.changes.length && <p role="status">{t('diffSame')}</p>}
        {result.incomplete && <p>{t('diffIncomplete')}</p>}
        {!!result.changes.length && <p>{t('diffAmbiguous')}</p>}
        {result.changes.map(change => {
          const item = change.after ?? change.before
          return <button key={`${item?.type}-${change.before?.index}-${change.after?.index}`} className={change.kind}
            aria-pressed={change === focus} onClick={() => setFocus(change)}>
            <strong>{symbols[change.kind]} {t(change.kind)}</strong> {item?.name || t('diffWire')} {item?.values.Label}
            {change.details.map((detail, i) => <div key={i}>{detailText(detail, result.names)}</div>)}
          </button>
        })}
      </div>
      <Diagram result={result} side="before" focus={focus} />
      <Diagram result={result} side="after" focus={focus} />
    </div>
  </dialog>
}
