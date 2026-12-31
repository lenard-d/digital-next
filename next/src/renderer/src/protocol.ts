/** Types of the messages the Java sidecar sends. They mirror de.neemann.digital.next. */

export type Box = [number, number, number, number]
/** x, y, direction (0 input, 1 output, 2 both), name */
export type PinInfo = [number, number, number, string]

export type ElementInfo = {
  name: string
  x: number
  y: number
  rot: number
  box: Box
  tbox: Box
  /** Content key of the SVG fragment. */
  k: string
  /** Present only the first time a key is sent. */
  svg?: string
  pins: PinInfo[]
  label?: string
  meta?: boolean
  interactive?: boolean
  error?: boolean
  file?: string
  missing?: boolean
}

export type WireInfo = { x1: number; y1: number; x2: number; y2: number; k: string; svg?: string }

export type Note = { x: number; y: number; text: string; arrow?: { x: number; y: number } }

export type Snapshot = {
  /** Only the reply to doc.extract includes the parts that stayed in the parent. */
  kept?: string[]
  addedTunnels?: boolean
  notes: Note[] | null
  docId: number
  /** The version that last removed or reordered parts. An index from an older version can mean another part. */
  numbering: number
  /** Wires that got other numbers since the last snapshot: old number to new numbers. A split wire has several. */
  wireMap?: Record<number, number[]>
  version: number
  /** Like version, but a save in the same folder does not change it. */
  revision: number
  file: string | null
  /** With `unsaved`, for doc.restore after a crash of the core. Tells if another program changed the file since. */
  fileHash: number
  /** The content in the file format, if there are unsaved changes. */
  unsaved?: string
  modified: boolean
  canUndo: boolean
  canRedo: boolean
  /** Opened from a file and changed since: "Revert to Opened Version" can restore it. */
  canRevert: boolean
  undoLabel?: string
  redoLabel?: string
  locked: boolean
  elements: ElementInfo[]
  wires: WireInfo[]
  /** Only the reply to doc.tidy: why the circuit stayed as it was. */
  notTidied?: 'UNCHANGED' | 'LOCKED' | 'TOO_LARGE' | 'MISSING_PART' | 'CONNECTIONS'
}

/** The core refused a request, because parts were renumbered after the interface chose its indices. */
export type Outdated = { outdated: true }

export type SimFrame = {
  docId: number
  elements?: ElementInfo[]
  wires?: WireInfo[]
  ek?: string[]
  wk?: string[]
  svgs?: Record<string, string>
  running: boolean
  micro: boolean
  realTime: boolean
  canStep: boolean
  canRunToBreak: boolean
  clocks: number
  status?: string
  /** Sent with the first frame: the recorded signals. */
  signals?: { names: string[]; bits: number[] }
  /** Values recorded since the last frame, one row per step. */
  rows?: string[][]
  drawings?: Drawing[]
  /** Text of Terminal components and pending keys of Keyboard components. */
  io?: IoDevice[]
  /** Pictures written while a GIF recording runs. */
  gifFrames?: number
  /** Displays that changed since the last frame. */
  displays?: Display[]
  /** Only in the first frame of a run up to the difference of a CPU. */
  cpuPlace?: CpuPlace
}

export type IoDevice = { kind: 'terminal' | 'keyboard'; label: string; text: string }

export type Display =
  | { id: number; kind: 'ledmatrix'; label: string; rows: number; data: string[]; color: string; persist: boolean; lastCol: number }
  | { id: number; kind: 'image'; label: string; png: string; width: number; height: number }
  | { id: number; kind: 'scope'; label: string; names: string[]; rows: string[][] }

export type FolderTestFile = { name: string; path: string; status: 'unknown' | 'passed' | 'failed' | 'error'; message: string }

export type Memory = { element: number; label: string; dataBits: number; addrBits: number; size: number; offset: number; pageSize: number; words: string[] }

export type SimError = { docId?: number; error: string; errorElements: number[]; errorWires: number[] }

export type LibNode = {
  name: string
  label: string
  leaf?: boolean
  custom?: boolean
  hidden?: boolean
  file?: string
  description?: string
  icon?: { svg: string; box: Box; tbox: Box; pins: PinInfo[] }
  children?: LibNode[]
}

export type Preview = { svg: string; box: Box; tbox: Box; x: number; y: number; rot: number; pins: PinInfo[] }

export type AttrType =
  | 'bool' | 'int' | 'long' | 'string' | 'text' | 'invalue' | 'color' | 'file' | 'rotation'
  | 'enum' | 'data' | 'testcase' | 'inverter' | 'colorscheme' | 'unsupported'

export type AttrInfo = {
  key: string
  name: string
  description: string
  secondary: boolean
  panel: string | null
  dependsOn?: string
  enabled: boolean
  type: AttrType
  value: unknown
  options?: ({ value: string; label: string } | string)[]
  suggestions?: number[]
  min?: number
  max?: number
  memory?: { docId: number; element: number; revision: number; bits: number; preload: boolean }
  directory?: boolean
  isDefault?: boolean
  default?: string
}

export type AttrsResult = { title: string; name?: string; help?: string; attrs: AttrInfo[] }

export type TestRow = { cells: { v: string; exp?: string; ok: boolean }[]; ok: boolean; desc?: string }
export type TestCaseResult = {
  name: string
  passed: boolean
  error?: string
  names: string[]
  rows: TestRow[]
  total: number
  failed: number
  truncated?: boolean
}
/** The results belong to the circuit with this revision. */
export type TestResults = { cases: TestCaseResult[]; revision: number }

export type CpuRole = 'registers' | 'pc' | 'program' | 'memory' | 'clock'
/** `place` is the subcircuit that contains the part, empty for the circuit itself. */
export type CpuPart = { id: string; name: string; place: string }
/** The parts of a CPU that the core found. `chosen` is the id of a part, or empty. */
export type CpuParts = { roles: Record<CpuRole, { options: CpuPart[]; chosen: string }>; revision: number }
/** An instruction and what a correct CPU changes. `value` is for the register or the store. */
export type CpuStep = { number: number; address: number; text: string; register?: number; store?: number; value?: number }
/** With `pcAhead`, a wrong jump without any effect can stay unseen. `wholeProgram` is false when the trace stops before the program does. */
type CpuCompared = { steps: number; wholeProgram: boolean; pipeline: boolean; pcAhead: boolean; memoryCompared: boolean; parts: Record<CpuRole, string>; revision: number }
export type CpuDifference = CpuCompared & {
  kind: 'register' | 'memory' | 'pc' | 'stuck'
  place: number
  expected: number
  actual: number
  /** Clock changes from the start until just before the difference. */
  halfCycles: number
  /** The correct change never came. */
  missing: boolean
  /** The circuit changed this instead. */
  other?: { place: number; value: number }
  /** The instruction that wrote into x0, if the wrong one reads x0. */
  zero?: CpuStep & { stored: number }
  /** The last instructions, the wrong one at the end. */
  context: CpuStep[]
}
/** The comparison was not possible. */
export type CpuProblem = { problem: string; args: string[]; revision: number }
export type CpuResult = CpuProblem | (CpuCompared & { kind: 'equal' }) | CpuDifference
/** Tells the simulation to run a program up to a difference. */
export type CpuRun = ({ program: string } | { path: string }) & Pick<CpuDifference, 'kind' | 'place' | 'expected' | 'actual' | 'parts' | 'halfCycles'>
/** The parts on the screen that hold the wrong value, or the subcircuit around them. No elements: the place is not known. */
export type CpuPlace = {
  elements: number[]
  /** Empty for a part without a label. */
  labels: string[]
  /** The kind of the part, for example "Register". */
  type?: string
  /** The subcircuit on the screen, and the file that contains the part. */
  inside?: string
  file?: string
  /** How many parts of this kind have the same label at this place. */
  same?: number
}

export type TruthTableResult = {
  canUndo?: boolean
  canRedo?: boolean
  inputs: string[]
  outputs: string[]
  rows: string[][]
  expressions: { name: string; expr: string; latex?: string }[]
  kmaps: KMap[]
  rowsTotal: number
  exprError?: string
}

export type KMap = {
  output: string
  vars: string[]
  width: number
  height: number
  cells: { row: number; col: number; value: string }[]
  headerTop: string[]
  headerLeft: string[]
  covers: { row: number; col: number; w: number; h: number; color: number }[]
}

/** A term of the minimization table: 0, 1 or - for each input, and the table rows it covers. */
export type MinimizeTerm = { pattern: string; minterms: number[]; dontCares: number[] }
/** The Quine-McCluskey steps for one output. A constant function has none. */
export type MinimizeTable =
  | { constant: '0' | '1' }
  | {
      /** `prime` is the index in `primes`; a term that only covers x has none. */
      rounds: (MinimizeTerm & { ones: number; combined: boolean; prime?: number })[][]
      primes: (MinimizeTerm & { expr: string; essential: boolean })[]
      /** All smallest solutions; the first one is used for circuits. */
      solutions: { expr: string; primes: number[] }[]
    }

/** A state of a state machine (.fsm), as the sidecar describes it. */
export type FsmState = { name: string; number: number; values: string; initial: boolean; defaultDC: boolean; x: number; y: number; r: number }
/** A transition between two states; x and y is the handle of its curve. */
export type FsmTransition = { from: number; to: number; condition: string; values: string; x: number; y: number }
/** A state machine open in the sidecar. */
export type Fsm = {
  fsmId: number
  version: number
  /** As in Snapshot, for states and transitions. */
  numbering: number
  file: string | null
  /** As in Snapshot. */
  fileHash: number
  unsaved?: string
  modified: boolean
  canUndo: boolean
  canRedo: boolean
  canRevert: boolean
  states: FsmState[]
  transitions: FsmTransition[]
}

export type Drawing = { svg: string; registers: [string, string][] } | 'clock' | 'device' | 'floating' | 'size' | 'fast' | 'expired'
