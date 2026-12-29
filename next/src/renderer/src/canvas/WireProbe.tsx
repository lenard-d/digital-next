import { useEffect, useMemo, useState } from 'react'
import { t } from '../../../shared/i18n'
import { core } from '../api'
import type { SimState } from '../store'
import { hitWire, type Pt, type View } from './geometry'
import { wireNumber, type WireReading } from './wireNumber'
import './wireProbe.css'

type Props = {
  docId: number
  sim: SimState
  pointer: Pt | null
  size: { w: number; h: number }
  view: View
}

export function WireProbe({ docId, sim, pointer, size, view }: Props) {
  const { wires } = sim
  const [keyboard, setKeyboard] = useState<number | null>(null)
  const hover = useMemo(() => pointer ? hitWire(wires, pointer, 5 / view.scale) : -1, [wires, pointer, view.scale])
  // The mouse takes over again when it moves. Otherwise it points at one wire and reads another.
  useEffect(() => {
    if (pointer) setKeyboard(null)
  }, [pointer])
  const index = keyboard ?? hover
  const wire = wires[index]
  const last = wires.length - 1
  const onKey = (e: React.KeyboardEvent<SVGGElement>) => {
    const from = Math.max(0, index)
    const keys = new Map([['ArrowLeft', from - 1], ['ArrowRight', from + 1], ['Home', 0], ['End', last]])
    const next = keys.get(e.key)
    if (next === undefined) return
    e.preventDefault()
    e.stopPropagation()
    setKeyboard(Math.max(0, Math.min(last, next)))
  }
  const screenX = (x: number) => view.x + x * view.scale
  const screenY = (y: number) => view.y + y * view.scale
  const mouse = keyboard === null ? pointer : null
  return (
    <g className="wire-probe" role="slider" aria-label={t('probeWire')} tabIndex={0}
      aria-valuemin={1} aria-valuemax={wires.length} aria-valuenow={index < 0 ? 1 : index + 1}
      onFocus={() => setKeyboard(0)} onBlur={() => setKeyboard(null)} onKeyDown={onKey}>
      {wire && (
        <>
          <line className="wire-hover" x1={screenX(wire.x1)} y1={screenY(wire.y1)}
            x2={screenX(wire.x2)} y2={screenY(wire.y2)} />
          <foreignObject width={Math.min(280, size.w)} height={180}
            x={Math.max(0, Math.min(size.w - 280, screenX(mouse?.x ?? (wire.x1 + wire.x2) / 2) + 14))}
            y={Math.max(0, Math.min(size.h - 180, screenY(mouse?.y ?? (wire.y1 + wire.y2) / 2) + 14))}>
            <Reading key={index} docId={docId} index={index} sim={sim} />
          </foreignObject>
        </>
      )}
    </g>
  )
}

function Reading({ docId, index, sim }: Pick<Props, 'docId' | 'sim'> & { index: number }) {
  const [reading, setReading] = useState<WireReading | null>(null)
  const frame = sim.realTime ? null : sim.wk
  useEffect(() => {
    let current = true
    let timer: number
    const read = async () => {
      try {
        const value = await core<WireReading>('sim.wireValue', { docId, wire: index })
        if (current) setReading(value)
      } catch {
        if (current) setReading(null)
      }
      if (current && !frame) timer = window.setTimeout(read, 200)
    }
    setReading(null)
    timer = window.setTimeout(read, 120)
    return () => {
      current = false
      clearTimeout(timer)
    }
  }, [docId, index, frame])
  if (!reading) return null
  const value = wireNumber(reading)
  return (
    <div className="wire-reading" role="status">
      <strong>{reading.name || t('probeUnnamed', index + 1)} · {reading.bits} bit</strong>
      {sim.realTime && <span>{t('probeSample')}</span>}
      {value.hex ? (
        <dl>
          <dt>Hex</dt><dd>{value.hex}</dd>
          <dt>{t('probeDecimal')}</dt><dd>{value.decimal}</dd>
          <dt>{t('probeSigned')}</dt><dd>{value.signed}</dd>
        </dl>
      ) : <span>{t('probeFloating')}</span>}
      <code>{value.binary.match(/.{1,4}(?=(.{4})*$)/g)?.join(' ')}</code>
    </div>
  )
}
