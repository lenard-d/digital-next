import { useEffect, useRef, useState } from 'react'
import { fileName, run } from '../actions'
import { core } from '../api'
import { t, type StringKey } from '../../../shared/i18n'
import type { CpuDifference, CpuPart, CpuPlace, CpuProblem, CpuRole, CpuStep } from '../protocol'
import type { DocState } from '../store'
import { choosePart, chooseProgram, chooseTraceFile, compareCpu, findParts, showDifference, type CpuProgram } from './comparison'

const ROLES: { role: CpuRole; label: StringKey }[] = [
  { role: 'registers', label: 'cpuRegisters' },
  { role: 'pc', label: 'cpuPc' },
  { role: 'program', label: 'cpuProgramMemory' },
  { role: 'memory', label: 'cpuDataMemory' },
  { role: 'clock', label: 'cpuClock' },
]
const PROGRAMS: Record<string, StringKey> = {
  arithmetic: 'cpuArithmetic',
  memory: 'cpuMemory',
  branches: 'cpuBranches',
  loop: 'cpuLoop',
  functions: 'cpuFunctions',
}
const PROBLEMS: Record<string, StringKey> = {
  noTrace: 'cpuNoTrace',
  damagedTrace: 'cpuDamagedTrace',
  emptyTrace: 'cpuEmptyTrace',
  missingRegisters: 'cpuMissingRegisters',
  missingPc: 'cpuMissingPc',
  missingProgram: 'cpuMissingProgram',
  missingClock: 'cpuMissingClock',
  absentRegisters: 'cpuAbsentRegisters',
  programTooLarge: 'cpuProgramTooLarge',
  wrongStart: 'cpuWrongStart',
  tooSlow: 'cpuTooSlow',
  stopped: 'cpuStopped',
  traceTooLong: 'cpuTraceTooLong',
}
/** Smaller numbers are easy to read without the hexadecimal form. */
const SMALL = 256

const hex = (v: number, digits = 1): string => '0x' + v.toString(16).padStart(digits, '0')

/** Registers and memory words hold 32 bits. Most programs mean them as numbers with a sign. */
function number(v: number): string {
  const signed = v | 0
  return signed >= 0 && signed < SMALL ? String(signed) : `${signed} (${hex(v, 8)})`
}

const programName = (p: CpuProgram): string => ('path' in p ? fileName(p.path) : t(PROGRAMS[p.program]))

/** Compares the CPU in the circuit with a correct RISC-V CPU and shows the first difference. */
export function CpuPanel({ doc }: { doc: DocState }): React.JSX.Element {
  const { id, cpu, snapshot, sim } = doc
  const revision = snapshot.revision
  const searched = !!cpu?.parts || !!cpu?.error
  useEffect(() => {
    if (!searched && !sim) void findParts(id)
  }, [id, searched, sim])

  if (!cpu) return <></>
  const chosen = 'path' in cpu.chosen ? 'file' : cpu.chosen.program
  const result = cpu.result
  const stale = !!result && result.revision !== revision
  return (
    <div className={stale ? 'cpu-check stale' : 'cpu-check'}>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          run(compareCpu(doc))
        }}
      >
        <fieldset disabled={!!sim || cpu.running}>
          <label>
            {t('cpuProgram')}
            <select
              value={chosen}
              onChange={(e) => {
                const v = e.target.value
                if (v === 'open') run(chooseTraceFile(doc))
                else chooseProgram(doc, v === 'file' ? { path: cpu.ownFile! } : { program: v })
              }}
            >
              {Object.entries(PROGRAMS).map(([p, label]) => (
                <option key={p} value={p}>
                  {t(label)}
                </option>
              ))}
              {cpu.ownFile && <option value="file">{fileName(cpu.ownFile)}</option>}
              <option value="open">{t('cpuOwnTrace')}</option>
            </select>
          </label>
          {cpu.parts &&
            ROLES.map(({ role, label }) => {
              const { options, chosen: part } = cpu.parts!.roles[role]
              return (
                <label key={role}>
                  {t(label)}
                  <select value={part} onChange={(e) => run(choosePart(doc, role, e.target.value))}>
                    {(part === '' || role === 'memory') && <option value="">{t(role === 'memory' ? 'cpuDoNotCompare' : 'cpuNotFound')}</option>}
                    {options.map((o) => (
                      <option key={o.id} value={o.id}>
                        {partName(o)}
                      </option>
                    ))}
                  </select>
                </label>
              )
            })}
          <button type="submit" className="primary">
            {t(cpu.running ? 'cpuRunning' : 'cpuCompare')}
          </button>
        </fieldset>
      </form>
      {cpu.error && <p className="cpu-problem">{cpu.error}</p>}
      <div role="status">
        {stale && <p>{t('cpuStale')}</p>}
        {result && programName(result.of) !== programName(cpu.chosen) && <p className="muted">{t('cpuResultOf', programName(result.of))}</p>}
        {result && (
          <div className="cpu-result">
            {'problem' in result ? (
              <p className="cpu-problem">{problem(result)}</p>
            ) : result.kind === 'equal' ? (
              <p className="cpu-sentence ok">{t('cpuEqual', result.steps, programName(result.of))}</p>
            ) : (
              <Difference result={result} onShow={sim || stale ? undefined : () => run(showDifference(id, { ...result, of: result.of }))} shown={sim?.cpuPlace} />
            )}
            {'kind' in result && result.kind === 'stuck' && <p className="muted">{t('cpuStuckHint')}</p>}
            {'kind' in result && result.pipeline && <p className="muted">{t(result.kind === 'equal' ? 'cpuPipelineEqual' : 'cpuPipeline')}</p>}
            {'kind' in result && result.kind === 'equal' && result.pcAhead && !result.pipeline && <p className="muted">{t('cpuPcAhead')}</p>}
            {'kind' in result && result.kind === 'equal' && !result.wholeProgram && <p className="muted">{t('cpuTraceEnds', result.steps)}</p>}
            {'kind' in result && !result.memoryCompared && <p className="muted">{t('cpuWithoutMemory')}</p>}
          </div>
        )}
      </div>
      {'program' in cpu.chosen && <Source key={cpu.chosen.program} program={cpu.chosen.program} />}
    </div>
  )
}

/** Parts with the same name and place get a number, in the order of the file. */
function partName(p: CpuPart): string {
  const copy = /#\d+$/.exec(p.id)?.[0]
  return (p.place ? `${p.name} (${p.place})` : p.name) + (copy ? ` ${copy}` : '')
}

function problem({ problem: code, args }: CpuProblem): string {
  return code in PROBLEMS ? t(PROBLEMS[code], ...args) : code
}

function Difference({ result: r, shown, onShow }: { result: CpuDifference; shown?: CpuPlace; onShow?: () => void }): React.JSX.Element {
  const step = r.context[r.context.length - 1]
  const wrong = useRef<HTMLTableRowElement>(null)
  useEffect(() => {
    void wrong.current?.scrollIntoView({ block: 'nearest' })
  }, [r, shown])
  return (
    <>
      <p className="cpu-sentence fail">
        {t('cpuAfter', step.number)} <code>{step.text}</code>: {difference(r)}
      </p>
      {r.other && <p>{t('cpuOther', place(r.kind, r.other.place), number(r.other.value))}</p>}
      {r.zero && (
        <p>
          {t('cpuZero', number(r.zero.stored), r.zero.number)} <code>{r.zero.text}</code>
        </p>
      )}
      {onShow && (
        <button type="button" onClick={onShow}>
          {t('cpuShow')}
        </button>
      )}
      {shown && (
        <>
          <p>{where(r, shown)}</p>
          {r.kind !== 'stuck' && <p className="muted">{t(r.missing ? 'cpuShownMissing' : isLateJump(r) ? 'cpuShownJump' : 'cpuShown')}</p>}
        </>
      )}
      <table className="data-table">
        <thead>
          <tr>
            <th>{t('cpuNumber')}</th>
            <th>{t('cpuAddress')}</th>
            <th>{t('cpuInstruction')}</th>
            <th>{t('cpuCorrect')}</th>
          </tr>
        </thead>
        <tbody>
          {r.context.map((s) => (
            <tr key={s.number} ref={s === step ? wrong : undefined} className={s === step ? 'fail' : ''}>
              <td>{s.number}</td>
              <td>{hex(s.address)}</td>
              <td>
                <code>{s.text}</code>
              </td>
              <td>{effect(s)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </>
  )
}

const place = (kind: CpuDifference['kind'], p: number): string => (kind === 'memory' ? t('cpuWord', hex(p)) : 'x' + p)

function difference(r: CpuDifference): string {
  switch (r.kind) {
    case 'stuck':
      return t('cpuStuck')
    case 'pc':
      return t('cpuWrongPc', hex(r.expected), hex(r.actual))
    default:
      return t('cpuWrongValue', place(r.kind, r.place), number(r.expected), number(r.actual))
  }
}

/** A pipeline shows a wrong jump only later, at the first wrong change behind it. The program counter is somewhere else then. */
const isLateJump = (r: CpuDifference): boolean => r.kind === 'pc' && r.pipeline

/** Where to look in the circuit, in one line. */
export function where(r: CpuDifference, p: CpuPlace): string {
  if (p.elements.length === 0) return t('cpuPlaceUnknown')
  const part = p.labels.length > 0 ? `${p.type} ${p.labels.map((l) => t('cpuPlaceLabel', l)).join(', ')}` : t('cpuPlaceNoLabel', p.type!)
  const inside = (p.inside ? t('cpuPlaceInside', p.inside) : '') + (p.file && p.file !== p.inside ? t('cpuPlaceFile', p.file) : '')
  const values = r.kind === 'pc' ? [hex(r.expected), hex(r.actual)] : [number(r.expected), number(r.actual)]
  if (isLateJump(r)) return t('cpuPlaceJump', part + inside, ...values, r.halfCycles + 1)
  const name = r.kind === 'pc' ? 'PC' : place(r.kind, r.place)
  const line = t('cpuPlace', part + inside, name, ...values, r.missing ? t('cpuPlaceFrom', r.halfCycles + 1) : r.halfCycles + 1)
  return p.same! > 1 ? `${line} ${t(p.inside ? 'cpuPlaceSameInside' : 'cpuPlaceSame', p.same!)}` : line
}

/** What the correct CPU changes. */
function effect(s: CpuStep): string {
  if (s.register !== undefined) return `x${s.register} = ${number(s.value!)}`
  if (s.store !== undefined) return t('cpuStores', hex(s.store), number(s.value!))
  return ''
}

function Source({ program }: { program: string }): React.JSX.Element {
  const [text, setText] = useState('')
  return (
    <details onToggle={(e) => e.currentTarget.open && !text && run(core<{ text: string }>('cpu.source', { program }).then((r) => setText(r.text)))}>
      <summary>{t('cpuSource')}</summary>
      <pre>{text}</pre>
    </details>
  )
}
