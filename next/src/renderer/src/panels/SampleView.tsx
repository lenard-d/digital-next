import type { DocState } from '../store'
import { t } from '../../../shared/i18n'
import { selectSample, useValues } from './values'
import './samples.css'

/** Replace the editable canvas while inspecting a measurement, even after Stop. */
export function SampleView({ doc, children }: { doc: DocState; children: React.ReactNode }) {
  const r = useValues(doc.id)
  if (!r || r.revision !== doc.snapshot.revision || r.selected === null) return children
  const sample = r.drawings[r.selected]
  const [x, y, right, bottom] = r.box ?? [0, 0, 1, 1]
  const step = t('sampleStep', r.selected + r.offset + 1)
  return (
    <section className="sample-view" aria-label={step}>
      <div className="sample-header">
        <strong>{step}</strong>
        <button type="button" onClick={() => selectSample(doc.id, null)}>{t('sampleReturn')}</button>
      </div>
      {typeof sample === 'string' ? (
        <p role="status">{t('sampleUnavailable')} {t(reasons[sample])}</p>
      ) : (
        <>
          <svg className="canvas-svg" viewBox={`${x - 24} ${y - 24} ${right - x + 48} ${bottom - y + 48}`}
            dangerouslySetInnerHTML={{ __html: sample.svg }} />
          {sample.registers.length > 0 && (
            <div className="sample-registers mono">
              {sample.registers.map(([name, value], i) => <span key={i}>{name || `R${i + 1}`} = {value}</span>)}
            </div>
          )}
        </>
      )}
    </section>
  )
}

const reasons = {
  clock: 'sampleClock',
  floating: 'sampleFloating',
  device: 'sampleDevice',
  size: 'sampleSize',
  fast: 'sampleFast',
  expired: 'sampleExpired',
} as const
