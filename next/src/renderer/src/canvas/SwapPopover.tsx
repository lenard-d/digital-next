import { useEffect, useRef, useState } from 'react'
import { run } from '../actions'
import type { DocState } from '../store'
import { ElementIcon } from '../palette/Palette'
import { t } from '../../../shared/i18n'
import { onlySaved } from '../sameCircuit'
import type { View } from './geometry'
import { applySwap, closeSwap, useSwap, type Swap, type SwapOption } from './swap'
import './swap.css'

const WIDTH = 280
const MAX_HEIGHT = 420
const GAP = 14
/** Leaves the wires at the part visible, if there is room for it. */
const DISTANCE = 36

/** The list of parts that can take the place of the selected ones. It stands beside them. */
export function SwapPopover({ doc, view, size }: { doc: DocState; view: View; size: { w: number; h: number } }): React.JSX.Element | null {
  const swap = useSwap((s) => s.swap)
  const valid = swap !== null && swap.docId === doc.id && onlySaved(swap.snapshot, doc.snapshot) && !doc.sim
  useEffect(() => {
    if (swap && !valid) closeSwap()
  }, [swap, valid])
  // The list belongs to this canvas.
  useEffect(() => () => useSwap.setState({ swap: null }), [doc.id])
  return valid ? <SwapList swap={swap} doc={doc} view={view} size={size} /> : null
}

function SwapList({ swap, doc, view, size }: { swap: Swap; doc: DocState; view: View; size: { w: number; h: number } }): React.JSX.Element {
  const { options } = swap
  const [cursor, setCursor] = useState(() => Math.max(0, options.findIndex((o) => o.fits)))
  const box = useRef<HTMLDivElement>(null)
  const rows = useRef<HTMLDivElement>(null)
  const current = options[cursor]

  useEffect(() => {
    rows.current?.focus()
    const outside = (e: PointerEvent): void => {
      if (!box.current?.contains(e.target as Node)) closeSwap()
    }
    window.addEventListener('pointerdown', outside, true)
    return () => window.removeEventListener('pointerdown', outside, true)
  }, [])

  useEffect(() => {
    rows.current?.children[cursor]?.scrollIntoView({ block: 'nearest' })
  }, [cursor])

  const apply = (o: SwapOption): void => {
    if (o.fits) run(applySwap(swap, o))
  }

  const onKeyDown = (e: React.KeyboardEvent): void => {
    if (e.metaKey || e.ctrlKey || e.altKey) return
    const last = options.length - 1
    if (e.key === 'ArrowDown') setCursor(cursor === last ? 0 : cursor + 1)
    else if (e.key === 'ArrowUp') setCursor(cursor === 0 ? last : cursor - 1)
    else if (e.key === 'Home') setCursor(0)
    else if (e.key === 'End') setCursor(last)
    else if (e.key === 'Enter' && !e.repeat) apply(current)
    else if (e.key === 'Escape') closeSwap()
    e.preventDefault()
    e.stopPropagation()
  }

  return (
    <>
      <svg className="swap-marks" width={size.w} height={size.h} aria-hidden>
        <g transform={`translate(${view.x} ${view.y}) scale(${view.scale})`}>
          {current.fits && current.looseWires.map((i) => {
            const w = doc.snapshot.wires[i]
            return w && <line key={i} x1={w.x1} y1={w.y1} x2={w.x2} y2={w.y2} />
          })}
        </g>
      </svg>
      <div
        ref={box}
        className="popover swap"
        role="dialog"
        aria-label={t('swapPart')}
        style={place(swap, doc, view, size)}
        onPointerDown={(e) => e.stopPropagation()}
        onPointerMove={(e) => e.stopPropagation()}
        onPointerUp={(e) => e.stopPropagation()}
        onDoubleClick={(e) => e.stopPropagation()}
        onWheel={(e) => e.stopPropagation()}
        onContextMenu={(e) => {
          e.preventDefault()
          e.stopPropagation()
        }}
      >
        <div className="swap-title">
          {swap.elements.length > 1 ? t('swapTitleMany', swap.elements.length, swap.label) : t('swapTitle', swap.label)}
        </div>
        <div
          ref={rows}
          className="swap-list"
          role="listbox"
          tabIndex={0}
          aria-label={t('swapPart')}
          aria-activedescendant={`dn-swap-${cursor}`}
          onKeyDown={onKeyDown}
        >
          {options.map((o, i) => (
            <div
              key={`${o.name}-${o.selectorBits}`}
              id={`dn-swap-${i}`}
              className="cmd-item"
              role="option"
              aria-selected={i === cursor}
              aria-disabled={!o.fits}
              onPointerMove={() => i !== cursor && setCursor(i)}
              onClick={() => apply(o)}
            >
              <ElementIcon node={{ icon: o.icon } as Parameters<typeof ElementIcon>[0]['node']} size={34} />
              <div className="swap-text">
                <div>{o.selectorBits > 0 ? t(o.selectorBits === 1 ? 'swapSelectorBit' : 'swapSelectorBits', o.label, o.selectorBits) : o.label}</div>
                <Notes o={o} />
              </div>
            </div>
          ))}
        </div>
      </div>
    </>
  )
}

/** A large multiplexer has many inputs. Their names are in order, so the first and the last ones are enough. */
const list = (names: string[]): string => (names.length > 6 ? `${names.slice(0, 2).join(', ')}, …, ${names[names.length - 1]}` : names.join(', '))

/** What the user has to know before the swap. */
function Notes({ o }: { o: SwapOption }): React.JSX.Element {
  if (!o.fits) return <div className="hint">{t('swapNoRoom')}</div>
  return (
    <>
      {o.loose.length > 0 && <div className="hint loose">{t('swapLoose', list(o.loose))}</div>}
      {o.open.length > 0 && <div className="hint">{t('swapOpen', list(o.open))}</div>}
      {o.lost.length > 0 && <div className="hint">{t('swapLost', list(o.lost))}</div>}
      {o.lostInputs.length > 0 && <div className="hint">{t('swapLostInput', list(o.lostInputs))}</div>}
      {o.lostOutputs.length > 0 && <div className="hint">{t('swapLostOutput', list(o.lostOutputs))}</div>}
    </>
  )
}

/** To the right of the parts, or to the left if there is no room. Always inside the canvas. */
function place(swap: Swap, doc: DocState, view: View, size: { w: number; h: number }): React.CSSProperties {
  const boxes = swap.elements.map((i) => doc.snapshot.elements[i].box)
  const left = Math.min(...boxes.map((b) => b[0])) * view.scale + view.x
  const right = Math.max(...boxes.map((b) => b[2])) * view.scale + view.x
  const top = Math.min(...boxes.map((b) => b[1])) * view.scale + view.y
  const lastX = size.w - WIDTH - GAP
  const x = right + GAP <= lastX ? Math.min(right + DISTANCE, lastX) : left - DISTANCE - WIDTH
  const maxHeight = Math.min(MAX_HEIGHT, size.h - 2 * GAP)
  return {
    width: WIDTH,
    maxHeight,
    left: Math.max(GAP, Math.min(x, lastX)),
    top: Math.max(GAP, Math.min(top, size.h - maxHeight - GAP)),
  }
}
