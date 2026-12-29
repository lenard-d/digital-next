import { useEffect, useState } from 'react'
import { core } from '../api'
import type { MinimizeTerm, MinimizeTable } from '../protocol'
import { t } from '../../../shared/i18n'
import { signalName } from './signalName'
import type { Table } from './tableSheet'
import './minimize.css'

/** Same limit as in MinimizationSteps.java. */
const MAX_INPUTS = 4

const STEPS = ['minimizeGroups', 'minimizeCombine', 'minimizePrimes', 'minimizeCover', 'minimizeResult'] as const

export type MinimizePlace = { output: number; step: number }

type Props = { table: Table; place: MinimizePlace; setPlace: (p: MinimizePlace) => void }
type Steps = Exclude<MinimizeTable, { constant: string }>

/** The Quine-McCluskey method for one output, one step at a time, as it is written on paper. */
export function MinimizeView({ table, place, setPlace }: Props): React.JSX.Element {
  const output = Math.min(place.output, table.outputs.length - 1)
  const tooLarge = table.inputs.length > MAX_INPUTS
  // The steps of an earlier table or output stay hidden until the new ones are there.
  const [answer, setAnswer] = useState<{ table: Table; output: number; steps?: MinimizeTable; error?: string } | null>(null)
  useEffect(() => {
    if (tooLarge) return
    let live = true
    core<MinimizeTable>('table.minimize', { tableId: table.tableId, output })
      .then((steps) => live && setAnswer({ table, output, steps }))
      .catch((e: Error) => live && setAnswer({ table, output, error: e.message }))
    return () => {
      live = false
    }
  }, [table, output, tooLarge])

  if (tooLarge) return <p className="muted">{t('minimizeTooLarge', MAX_INPUTS + 1, table.inputs.length)}</p>
  const current = answer?.table === table && answer.output === output ? answer : null
  const name = signalName(table.outputs[output])
  return (
    <div className="minimize">
      {table.outputs.length > 1 && (
        <div className="segmented small" role="group" aria-label={t('outputs')}>
          {table.outputs.map((o, i) => (
            <button key={i} type="button" aria-pressed={i === output} onClick={() => setPlace({ ...place, output: i })}>
              {signalName(o)}
            </button>
          ))}
        </div>
      )}
      {current?.error && <p className="analysis-error inline" role="alert">{current.error}</p>}
      {current?.steps && ('constant' in current.steps ? (
        <>
          <p>{t(current.steps.constant === '1' ? 'minimizeAlwaysOne' : 'minimizeAlwaysZero', name)}</p>
          <p className="minimize-result mono">{name} = {current.steps.constant}</p>
        </>
      ) : (
        <StepView steps={current.steps} inputs={table.inputs.map(signalName)} name={name} step={place.step} setStep={(step) => setPlace({ output, step })} />
      ))}
    </div>
  )
}

function StepView({ steps, inputs, name, step, setStep }: { steps: Steps; inputs: string[]; name: string; step: number; setStep: (n: number) => void }): React.JSX.Element {
  const onKeyDown = (e: React.KeyboardEvent<HTMLDivElement>): void => {
    const next = e.key === 'ArrowRight' ? step + 1 : e.key === 'ArrowLeft' ? step - 1 : -1
    if (next < 0 || next >= STEPS.length) return
    e.preventDefault()
    setStep(next)
    e.currentTarget.querySelectorAll('button')[next].focus()
  }
  return (
    <>
      <div className="segmented minimize-steps" role="tablist" aria-label={t('minimize')} onKeyDown={onKeyDown}>
        {STEPS.map((key, i) => (
          <button key={key} type="button" role="tab" aria-selected={i === step} tabIndex={i === step ? 0 : -1} onClick={() => setStep(i)}>
            {i + 1} {t(key)}
          </button>
        ))}
      </div>
      <div role="tabpanel" aria-label={t(STEPS[step])} className="minimize-step">
        {step === 0 && <Groups steps={steps} inputs={inputs} name={name} />}
        {step === 1 && <Rounds steps={steps} />}
        {step === 2 && <Primes steps={steps} inputs={inputs} />}
        {step === 3 && <Cover steps={steps} />}
        {step === 4 && <Result steps={steps} name={name} />}
      </div>
    </>
  )
}

const primeName = (i: number): string => `P${i + 1}`
const primeNames = (list: number[]): string => list.map(primeName).join(', ')

/** The rows of a term in ascending order. A row with x is in brackets. */
const rowNumbers = (term: MinimizeTerm): string =>
  [...term.minterms, ...term.dontCares]
    .sort((a, b) => a - b)
    .map((m) => (term.dontCares.includes(m) ? `(${m})` : String(m)))
    .join(', ')

/** One table body for each number of ones, so the groups are visible. */
function byOnes<T extends MinimizeTerm & { ones: number }>(round: T[]): T[][] {
  return [...new Set(round.map((r) => r.ones))].map((ones) => round.filter((r) => r.ones === ones))
}

function Groups({ steps, inputs, name }: { steps: Steps; inputs: string[]; name: string }): React.JSX.Element {
  return (
    <>
      <p>{t('minimizeGroupsText')}</p>
      <div className="table-scroll" tabIndex={0}>
        <table className="data-table">
          <thead>
            <tr>
              <th>{t('minimizeOnes')}</th>
              <th>{t('minimizeRow')}</th>
              {inputs.map((n, i) => <th key={i}>{n}</th>)}
              <th className="first-out">{name}</th>
            </tr>
          </thead>
          {byOnes(steps.rounds[0]).map((group) => (
            <tbody key={group[0].ones}>
              {group.map((term, i) => (
                <tr key={term.pattern}>
                  {i === 0 && <th scope="rowgroup" rowSpan={group.length}>{term.ones}</th>}
                  <td className="mono">{[...term.minterms, ...term.dontCares][0]}</td>
                  {[...term.pattern].map((bit, j) => <td key={j} className="mono">{bit}</td>)}
                  <td className="mono first-out">{term.dontCares.length ? 'x' : '1'}</td>
                </tr>
              ))}
            </tbody>
          ))}
        </table>
      </div>
    </>
  )
}

function Rounds({ steps }: { steps: Steps }): React.JSX.Element {
  const hasX = steps.rounds[0].some((r) => r.dontCares.length)
  return (
    <>
      <p>{t(steps.rounds.length > 1 ? 'minimizeCombineText' : 'minimizeCombineNone')} {hasX && t('minimizeBrackets')}</p>
      <div className="table-scroll minimize-rounds" tabIndex={0}>
        {steps.rounds.map((round, n) => (
          <table key={n} className="data-table">
            <thead>
              <tr><th colSpan={3}>{n === 0 ? t('minimizeStart') : t('minimizeRound', n)}</th></tr>
            </thead>
            {byOnes(round).map((group) => (
              <tbody key={group[0].ones}>
                {group.map((term) => (
                  <tr key={term.pattern}>
                    <td className="mono rows">{rowNumbers(term)}</td>
                    <td className="mono">{term.pattern}</td>
                    <td className="mark">
                      {term.combined ? <span role="img" aria-label={t('minimizeCombined')}>✓</span>
                        : term.prime !== undefined ? <strong>{primeName(term.prime)}</strong>
                          : <span className="muted">{t('minimizeOnlyX')}</span>}
                    </td>
                  </tr>
                ))}
              </tbody>
            ))}
          </table>
        ))}
      </div>
    </>
  )
}

function Primes({ steps, inputs }: { steps: Steps; inputs: string[] }): React.JSX.Element {
  const hasX = steps.primes.some((p) => p.dontCares.length)
  const skipped = steps.rounds.flat().some((r) => !r.combined && r.prime === undefined)
  return (
    <>
      <p>{t('minimizePrimesText')} {hasX && t('minimizeBrackets')} {skipped && t('minimizeSkipped')}</p>
      <div className="table-scroll" tabIndex={0}>
        <table className="data-table">
          <thead>
            <tr>
              <th aria-label={t('minimizePrimes')} />
              {inputs.map((n, i) => <th key={i}>{n}</th>)}
              <th className="text">{t('minimizeTerm')}</th>
              <th className="text">{t('minimizeRows')}</th>
            </tr>
          </thead>
          <tbody>
            {steps.primes.map((p, i) => (
              <tr key={p.pattern}>
                <th scope="row">{primeName(i)}</th>
                {[...p.pattern].map((bit, j) => <td key={j} className="mono">{bit}</td>)}
                <td className="mono text">{p.expr}</td>
                <td className="mono text">{rowNumbers(p)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  )
}

function Cover({ steps }: { steps: Steps }): React.JSX.Element {
  const { primes } = steps
  const columns = steps.rounds[0].flatMap((r) => r.minterms).sort((a, b) => a - b)
  const essential = primes.filter((p) => p.essential)
  const alone = (p: MinimizeTerm, m: number): boolean => primes.every((o) => o === p || !o.minterms.includes(m))
  return (
    <>
      <p>
        {t(essential.length ? 'minimizeCoverText' : 'minimizeCoverNone')}{' '}
        {steps.rounds[0].some((r) => r.dontCares.length) && t('minimizeCoverX')}
      </p>
      <div className="table-scroll" tabIndex={0}>
        <table className="data-table minimize-cover">
          <thead>
            <tr>
              <th aria-label={t('minimizePrimes')} />
              {columns.map((m) => <th key={m}>{m}</th>)}
              <th className="text">{t('minimizeTerm')}</th>
            </tr>
          </thead>
          <tbody>
            {primes.map((p, i) => (
              <tr key={p.pattern} className={p.essential ? 'essential' : undefined}>
                <th scope="row">{primeName(i)}</th>
                {columns.map((m) => (
                  <td key={m}>{p.minterms.includes(m) && <span className={alone(p, m) ? 'alone' : undefined}>×</span>}</td>
                ))}
                <td className="text"><span className="mono">{p.expr}</span>{p.essential && <span className="muted small"> {t('minimizeEssential')}</span>}</td>
              </tr>
            ))}
          </tbody>
          {essential.length > 0 && (
            <tfoot>
              <tr>
                <th aria-label={t('minimizeCovered')} />
                {columns.map((m) => <td key={m}>{essential.some((p) => p.minterms.includes(m)) && '✓'}</td>)}
                <td className="text muted small">{t('minimizeCovered')}</td>
              </tr>
            </tfoot>
          )}
        </table>
      </div>
    </>
  )
}

function Result({ steps, name }: { steps: Steps; name: string }): React.JSX.Element {
  const [index, setIndex] = useState(0)
  const { primes, solutions } = steps
  const solution = solutions[index]
  const essential = solution.primes.filter((p) => primes[p].essential)
  const chosen = solution.primes.filter((p) => !primes[p].essential)
  const covered = new Set(essential.flatMap((p) => primes[p].minterms))
  const open = steps.rounds[0].flatMap((r) => r.minterms).filter((m) => !covered.has(m)).sort((a, b) => a - b)
  return (
    <>
      {essential.length > 0 && <p>{t('minimizeResultEssential', primeNames(essential))}</p>}
      {open.length === 0 ? <p>{t('minimizeResultDone')}</p> : <p>{t('minimizeResultOpen', open.join(', '), primeNames(chosen))}</p>}
      <p className="minimize-result mono">{name} = {solution.expr}</p>
      {solutions.length > 1 && (
        <div className="minimize-solutions">
          <button type="button" aria-label={t('minimizePrevious')} disabled={index === 0} onClick={() => setIndex(index - 1)}>‹</button>
          <span role="status">{t('minimizeSolution', index + 1, solutions.length)}</span>
          <button type="button" aria-label={t('minimizeNext')} disabled={index === solutions.length - 1} onClick={() => setIndex(index + 1)}>›</button>
          <span className="muted small">{t('minimizeSameSize')}</span>
        </div>
      )}
    </>
  )
}
