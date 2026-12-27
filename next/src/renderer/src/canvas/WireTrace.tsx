import { useEffect, useState } from 'react'
import { t, type StringKey } from '../../../shared/i18n'
import { core } from '../api'
import { run } from '../actions'
import type { Selection } from '../store'
import type { WireInfo } from '../protocol'
import './wireTrace.css'

type Step = { name: string; bit: number; state: string; reason: Extract<StringKey, `trace${string}`>; detail?: string | number }
type Trace = Selection & { bits: number; steps: Step[] }
type Target = { wire: number; bit: number }

export function useWireTrace(docId: number, running: boolean) {
  const [target, setTarget] = useState<Target | null>(null)
  const [result, setResult] = useState<Trace | null>(null)
  useEffect(() => {
    setTarget(null)
  }, [docId, running])
  useEffect(() => {
    setResult(null)
    if (!running || !target) return
    let current = true
    run(core<Trace>('sim.trace', { docId, ...target }).then(trace => {
      if (current) setResult(trace)
    }))
    return () => { current = false }
  }, [docId, running, target])
  return { target, result, setTarget }
}

export function WireTrace({ trace, wires }: { trace: ReturnType<typeof useWireTrace>; wires: WireInfo[] }) {
  const { target, result, setTarget } = trace
  const [number, setNumber] = useState('1')
  useEffect(() => {
    if (target) setNumber(String(target.wire + 1))
  }, [target])
  const wire = wires[Number(number) - 1]
  return (
    <aside className="wire-trace" aria-label={t('traceTitle')}
      onPointerDown={e => e.stopPropagation()} onPointerUp={e => e.stopPropagation()}
      onWheel={e => e.stopPropagation()} onDoubleClick={e => e.stopPropagation()}
      onKeyDown={e => { if (e.key === 'Escape') setTarget(null) }}>
      <form onSubmit={e => {
        e.preventDefault()
        if (wire) setTarget({ wire: Number(number) - 1, bit: 0 })
      }}>
        <label>{t('traceWire')} <input type="number" min={1} max={wires.length} required value={number}
          onChange={e => setNumber(e.target.value)} /></label>
        <button type="submit">{t('traceTitle')}</button>
        {target && <button type="button" onClick={() => setTarget(null)}>{t('close')}</button>}
      </form>
      {target && result && <>
        <div>{t('traceSnapshot', target.wire + 1)} {result.bits > 1 &&
          <label>Bit <select value={target.bit} onChange={e => setTarget({ ...target, bit: Number(e.target.value) })}>
            {Array.from({ length: result.bits }, (_, bit) => <option key={bit}>{bit}</option>)}
          </select></label>}
        </div>
        <ol aria-live="polite">
          {result.steps.map((step, i) => <li key={i}>
            <strong>{step.name} [{step.bit}] = {step.state}</strong> {t(step.reason, step.detail ?? '')}
          </li>)}
        </ol>
      </>}
    </aside>
  )
}
