import { memo, useEffect, useState } from 'react'
import { t } from '../../../shared/i18n'
import { core } from '../api'
import type { Snapshot } from '../protocol'
import type { Pt, View } from './geometry'
import './wiring.css'

type Finding = Pt & { kind: 'open' | 'gap' | 'nearOutput' | 'shared' | 'error'; detail: string }

function explain(f: Finding): string {
  switch (f.kind) {
    case 'open': return t('wiringOpen', f.detail)
    case 'gap': return t('wiringGap', f.detail)
    case 'nearOutput': return t('wiringNearOutput')
    case 'shared': return t('wiringShared')
    case 'error': return f.detail
  }
}

const Marks = memo(function Marks({ items, view, active }: { items: Finding[]; view: View; active: number }) {
  return (
    <svg className="wiring-marks" aria-hidden="true">
      {items.map((f, i) => (
        <circle key={i} cx={view.x + f.x * view.scale} cy={view.y + f.y * view.scale}
          stroke={f.kind === 'shared' || f.kind === 'nearOutput' ? 'var(--accent)' : 'var(--danger)'} r={active === i ? 10 : 6} />
      ))}
    </svg>
  )
})

type Props = {
  snapshot: Snapshot
  view: View
  size: { w: number; h: number }
  setView: (view: View) => void
  pointer: Pt | null
}

/** Mounted per revision, so a save keeps the marks. Pointer movement never starts a check or changes the revision. */
export function WiringMarks({ snapshot, view, size, setView, pointer }: Props) {
  const [items, setItems] = useState<Finding[]>([])
  const [selected, select] = useState(-1)
  const { docId, revision } = snapshot
  useEffect(() => {
    let current = true
    const timer = setTimeout(() => {
      void core<Finding[]>('doc.wiring', { docId, revision }).then((result) => {
        if (current) setItems(result)
      }).catch(() => { /* A closed document no longer needs marks. */ })
    }, 550)
    return () => {
      current = false
      clearTimeout(timer)
    }
  }, [docId, revision])

  if (!items.length) return null
  const hovered = pointer ? items.findIndex((f) => Math.hypot(f.x - pointer.x, f.y - pointer.y) * view.scale <= 10) : -1
  const active = hovered >= 0 ? hovered : selected
  function next() {
    const index = (selected + 1) % items.length
    const { x, y } = items[index]
    const scale = Math.max(1, view.scale)
    setView({ x: size.w / 2 - x * scale, y: size.h / 2 - y * scale, scale })
    select(index)
  }
  return (
    <>
      <Marks items={items} view={view} active={active} />
      <div className="wiring-note" onPointerDown={(e) => e.stopPropagation()} onDoubleClick={(e) => e.stopPropagation()}>
        <button type="button"
          title={t('wiringNext')} aria-label={`${t('wiringNext')} (${items.length})`} onClick={next}>
          {selected >= 0 && `${selected + 1} / `}{items.length} →
        </button>
        <span role="status">{active >= 0 && explain(items[active])}</span>
      </div>
    </>
  )
}
