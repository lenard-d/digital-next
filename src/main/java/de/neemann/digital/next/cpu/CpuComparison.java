/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next.cpu;

import de.neemann.digital.core.Model;
import de.neemann.digital.core.ModelEventType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Runs the program of a trace on the circuit and finds the first instruction that does something else.
 * <p>
 * It does not compare clock cycles, because a multi cycle CPU needs several for one instruction. It
 * compares three sequences, each in its own order: the changes of the registers, the changes of the
 * memory and the values of the program counter. A write of the value that is there already is no
 * change. The first difference of each sequence belongs to an instruction, and the earliest one is
 * the result.
 * <p>
 * The program counter tells which instruction runs. In some CPUs it already points to the next one
 * then ({@link #pcEarly}). In a pipeline it is far ahead and also shows instructions that are thrown
 * away, so there it is not compared.
 */
public final class CpuComparison {
    /** Half clock cycles without any progress until the CPU counts as stuck. A serial shifter needs many. */
    private static final int STUCK = 400;
    /** After the first difference: half cycles to look for one of an earlier instruction in another sequence. */
    private static final int LOOK_BACK = 24;
    /** Half cycles in the endless loop at the end of the program, where nothing may change any more. */
    private static final int LOOK_AFTER = 24;
    /** In a pipeline a store is missing when the registers are this many instructions further. */
    private static final int PIPELINE_DEPTH = 8;
    /** Half cycles that a jump takes in a pipeline, with the instructions that are thrown away. */
    private static final int SLOWEST_IN_PIPELINE = 10;
    private static final long TIME_LIMIT_MS = 20000;
    private static final long WORD = 0xffffffffL;

    /**
     * What is different
     */
    public enum Kind {
        /** Nothing */
        EQUAL,
        /** A register */
        REGISTER,
        /** A word in the memory */
        MEMORY,
        /** The address of the next instruction */
        PC,
        /** The CPU does not go on */
        STUCK
    }

    /** A value that the correct CPU changes. The place is the number of a register or of a word in the memory. */
    private static final class Change {
        private final int step;
        private final int place;
        private final long value;
        /** The address does not exist in the RAM, so the circuit may ignore the store. */
        private final boolean optional;

        private Change(int step, int place, long value, boolean optional) {
            this.step = step;
            this.place = place;
            this.value = value;
            this.optional = optional;
        }
    }

    /**
     * The first difference
     */
    public static final class Result {
        private final Kind kind;
        private final int step;
        private long place;
        private long expected;
        private long actual;
        private long otherPlace = -1;
        private long otherValue;
        private int zeroStep = -1;
        private long zeroValue;
        private int halfCycles;
        private boolean pipeline;
        private boolean pcAhead;
        private boolean memoryCompared;
        private boolean missing;

        private Result(Kind kind, int step) {
            this.kind = kind;
            this.step = step;
        }

        /**
         * @return what is different
         */
        public Kind getKind() {
            return kind;
        }

        /**
         * @return the index of the instruction
         */
        public int getStep() {
            return step;
        }

        /**
         * @return the number of the register or the address of the word in the memory
         */
        public long getPlace() {
            return place;
        }

        /**
         * @return the correct value
         */
        public long getExpected() {
            return expected;
        }

        /**
         * @return the value in the circuit
         */
        public long getActual() {
            return actual;
        }

        /**
         * @return the place that the circuit changed instead, -1 if there is none
         */
        public long getOtherPlace() {
            return otherPlace;
        }

        /**
         * @return the value at that other place
         */
        public long getOtherValue() {
            return otherValue;
        }

        /**
         * @return the index of the instruction that wrote into x0, if the wrong instruction reads x0. Otherwise -1.
         */
        public int getZeroStep() {
            return zeroStep;
        }

        /**
         * @return the value in x0
         */
        public long getZeroValue() {
            return zeroValue;
        }

        /**
         * @return true if the correct change never came. Then no clock change shows the difference.
         */
        public boolean isMissing() {
            return missing;
        }

        /**
         * @return how often the clock changes until just before the difference
         */
        public int getHalfCycles() {
            return halfCycles;
        }

        /**
         * @return true if the CPU is a pipeline. Then the program counter was not compared.
         */
        public boolean isPipeline() {
            return pipeline;
        }

        /**
         * @return true if the program counter shows a later instruction than the one that runs. Then a wrong jump
         * without any effect on registers and memory can stay unseen. Always true for a pipeline.
         */
        public boolean isPcAhead() {
            return pcAhead;
        }

        /**
         * @return false if there is no memory to compare
         */
        public boolean isMemoryCompared() {
            return memoryCompared;
        }
    }

    private final CpuParts parts;
    private final CpuTrace trace;
    private final List<CpuTrace.Step> steps;

    private final ArrayList<Change> registerChanges = new ArrayList<>();
    private final ArrayList<Change> memoryChanges = new ArrayList<>();
    private int nextRegister;
    private int nextMemory;

    private final long[] registers = new long[CpuParts.REGISTERS];
    private CpuParts.DataMemory memory;
    private final Map<Integer, Long> words = new HashMap<>();
    private final TreeSet<Integer> touched = new TreeSet<>();

    /** The instruction whose address is in the program counter. */
    private int pcStep;
    /** The program counter already shows the address after this instruction, but the instruction jumps. */
    private boolean pcBetween;
    private int pcBetweenSince;
    /** Half clock cycles of the shortest instruction until now. */
    private int shortest = Integer.MAX_VALUE;
    /** The program counter shows the next instruction while one still runs. Learned from the changes that are correct. */
    private boolean pcEarly;
    /** At least once. A store and a register can change in different stages, so the last change alone does not tell it. */
    private boolean pcWasEarly;
    private long lastPc;
    /** The program counter was at the correct address shortly after its difference, as in a pipeline that throws instructions away. */
    private boolean cameBack;
    private int pcAfterDifference;
    private int pcScale = 1;
    private final int[] arrival;

    private boolean pipeline;
    private int waitForPipeline;
    private boolean waited;
    /** A register changed by an instruction that does not jump. Behind a jump and before a store, a pipeline looks shorter than it is. */
    private boolean leadKnown;
    private int zeroStep = -1;

    private int now;
    private int lastProgress;
    private Result registerResult;
    private Result memoryResult;
    private Result pcResult;
    private int firstDifference = -1;
    private Exception error;

    /**
     * Creates a new comparison
     *
     * @param parts the parts of the CPU, all of them chosen
     * @param trace what a correct CPU does
     */
    public CpuComparison(CpuParts parts, CpuTrace trace) {
        this.parts = parts;
        this.trace = trace;
        steps = trace.getSteps();
        arrival = new int[steps.size()];
    }

    /**
     * Compares
     *
     * @return the first difference
     * @throws Exception if the circuit has an error, or a {@link CpuProblem}
     */
    public Result run() throws Exception {
        pcScale = parts.countsWords() ? CpuParts.WORD_BYTES : 1;
        parts.load(trace);
        TreeSet<Integer> missing = new TreeSet<>();
        for (CpuTrace.Step s : steps)
            if (s.getRegister() > 0 && !parts.hasRegister(s.getRegister()))
                missing.add(s.getRegister());
        if (!missing.isEmpty())
            throw new CpuProblem("absentRegisters", "x" + missing.toString().replaceAll("[\\[\\]]", "").replace(", ", ", x"));

        memory = parts.getMemory();
        if (memory != null)
            for (long address : trace.getWords().keySet())
                words.put(memory.indexOf(address), memory.getWord(memory.indexOf(address)));
        findChanges();

        Model model = parts.getModel();
        model.addObserver(event -> error = event.getCause(), ModelEventType.ERROR_OCCURRED);
        model.init();
        checkRunning(model);
        parts.clearRegisters();
        if (memory != null)
            memory.addListener(touched::add);
        for (int i = 0; i < registers.length; i++)
            registers[i] = parts.getRegister(i);
        lastPc = parts.getPc();
        if (lastPc * pcScale != (steps.get(0).getAddress() & pcMask()))
            throw new CpuProblem("wrongStart", hex(steps.get(0).getAddress()), hex(lastPc * pcScale));

        long timeout = System.currentTimeMillis() + TIME_LIMIT_MS;
        while (true) {
            now++;
            parts.halfCycle();
            checkRunning(model);
            compareRegisters();
            compareMemory();
            comparePc();
            findMissing();

            if (firstDifference >= 0 && waitForPipeline == 0 && now > firstDifference + patience())
                return finish(isPcDoubtful() ? new Result(Kind.EQUAL, steps.size() - 1) : earliest());
            if (firstDifference < 0 && isComplete() && (!trace.endsInLoop() || now > lastProgress + LOOK_AFTER))
                return finish(new Result(Kind.EQUAL, steps.size() - 1));
            if (firstDifference < 0 && !isComplete() && now > lastProgress + STUCK)
                stuck();
            if (System.currentTimeMillis() > timeout)
                throw new CpuProblem("tooSlow", pcStep + 1, steps.size());
        }
    }

    private void checkRunning(Model model) throws Exception {
        if (error != null)
            throw error;
        if (!model.isRunning())
            throw new CpuProblem("stopped");
    }

    private static String hex(long value) {
        return "0x" + Long.toHexString(value);
    }

    /** Collects what the correct CPU changes. */
    private void findChanges() {
        long[] x = new long[CpuParts.REGISTERS];
        HashMap<Integer, Long> m = new HashMap<>(words);
        for (int i = 0; i < steps.size(); i++) {
            CpuTrace.Step s = steps.get(i);
            int r = s.getRegister();
            if (r > 0 && x[r] != s.getValue()) {
                x[r] = s.getValue();
                registerChanges.add(new Change(i, r, s.getValue(), false));
            }
            if (s.getStoreSize() > 0 && memory != null) {
                int index = memory.indexOf(s.getStoreAddress());
                long old = m.getOrDefault(index, 0L);
                long word = store(old, s);
                if (word != old) {
                    m.put(index, word);
                    memoryChanges.add(new Change(i, index, word, s.getStoreAddress() >= memory.getBytes()));
                }
            }
        }
    }

    private static long store(long word, CpuTrace.Step s) {
        int shift = (int) (s.getStoreAddress() % CpuParts.WORD_BYTES) * 8;
        long mask = (1L << s.getStoreSize() * 8) - 1 << shift;
        return word & ~mask | s.getStoreValue() << shift & mask;
    }

    /** The instruction that runs now, as far as the program counter tells it. */
    private int currentStep() {
        return pcEarly && !pcBetween && pcStep > 0 ? pcStep - 1 : pcStep;
    }

    private void progress() {
        lastProgress = now;
    }

    private void compareRegisters() {
        for (int r = 0; r < registers.length; r++) {
            long value = parts.getRegister(r);
            if (value == registers[r])
                continue;
            registers[r] = value;
            if (r == 0)
                // Many correct circuits store it and never read it. It only explains a later difference.
                zeroStep = pipeline ? firstWithTarget(0, nextRegister == 0 ? 0 : registerChanges.get(nextRegister - 1).step + 1, steps.size()) : currentStep();
            else if (registerResult == null) {
                Change c = nextRegister < registerChanges.size() ? registerChanges.get(nextRegister) : null;
                if (c != null && c.place == r && c.value == value) {
                    nextRegister++;
                    learn(c);
                    leadKnown |= nextAddress(c.step) == behind(c.step) && !steps.get(c.step).isJump();
                } else if (c != null || !isPastEnd())
                    registerResult = difference(Kind.REGISTER, c, r, value);
            }
        }
    }

    private void compareMemory() {
        for (int index : touched) {
            long value = memory.getWord(index);
            if (value == words.getOrDefault(index, 0L))
                continue;
            words.put(index, value);
            if (memoryResult != null)
                continue;
            int n = nextMemory;
            while (n < memoryChanges.size() && memoryChanges.get(n).optional
                    && (memoryChanges.get(n).place != index || memoryChanges.get(n).value != value))
                n++;
            Change c = n < memoryChanges.size() ? memoryChanges.get(n) : null;
            if (c != null && c.place == index && c.value == value) {
                nextMemory = n + 1;
                learn(c);
            } else if (c != null || !isPastEnd())
                memoryResult = difference(Kind.MEMORY, c, index, value);
        }
        touched.clear();
    }

    /**
     * The trace stops in the middle of the program. The CPU can already run the instructions after it. It is never
     * there before it had a clock cycle for each instruction. As long as the lead is not known, the program counter
     * must be at the end of the trace, or a jump has confused it.
     */
    private boolean isPastEnd() {
        if (trace.endsInLoop() || now < 2 * steps.size())
            return false;
        return pipeline || !leadKnown && pcResult != null || (!leadKnown || pcWasEarly) && pcStep == steps.size() - 1;
    }

    /** As long as the lead is not known, a jump in a pipeline looks like a wrong program counter. */
    private boolean seesOnlyPc() {
        return !leadKnown && registerResult == null && memoryResult == null;
    }

    /** Half cycles to wait after the first difference. If it can be a pipeline, its next correct change must have the time to come. */
    private int patience() {
        if (!seesOnlyPc())
            return LOOK_BACK;
        int next = pcStep;
        if (nextRegister < registerChanges.size())
            next = Math.max(next, registerChanges.get(nextRegister).step);
        if (nextMemory < memoryChanges.size())
            next = Math.max(next, memoryChanges.get(nextMemory).step);
        return STUCK + (next - pcStep) * SLOWEST_IN_PIPELINE;
    }

    /** All changes are correct, and none of them tells if the CPU did not jump or if it only fetched ahead. */
    private boolean isPcDoubtful() {
        if (!seesOnlyPc() || !cameBack || !hasAllChanges())
            return false;
        pcWasEarly = true;
        return true;
    }

    /** A correct change shows how the program counter of this CPU relates to the instruction that runs. */
    private void learn(Change c) {
        progress();
        if (waitForPipeline > 0 || !leadKnown && (pcResult != null || pcBetween && pcStep > c.step)) {
            // The change is correct, but the program counter was somewhere else already, or two instructions further.
            waitForPipeline = 0;
            pipeline = true;
            pcResult = null;
            if (registerResult == null && memoryResult == null)
                firstDifference = -1;
        }
        if (!pipeline && pcResult == null)
            pcEarly = pcBetween || pcStep == c.step + 1;
        pcWasEarly |= pcEarly;
    }

    private Result difference(Kind kind, Change wanted, int place, long value) {
        boolean pcKnown = !pipeline && pcResult == null && waitForPipeline == 0;
        int current = pcKnown ? currentStep() : steps.size() - 1;
        int step = wanted == null ? current : Math.min(current, wanted.step);
        if (pcKnown && (wanted == null || wanted.step > step) && behindJumpChanges(kind, step, place)) {
            pcResult = didNotJump(step);
            return null;
        }
        if (!pcKnown && (pipeline || nextRegister + nextMemory == 0) && kind == Kind.REGISTER && wanted != null && wanted.place != place) {
            // The program counter does not help. Look at the instructions in between.
            int from = nextRegister == 0 ? 0 : registerChanges.get(nextRegister - 1).step + 1;
            for (int i = from; i < wanted.step; i++)
                if (nextAddress(i) != behind(i) && CpuTrace.target(wordBehind(i)) == place) {
                    Result r = didNotJump(i);
                    r.halfCycles = now - 1;
                    return r;
                }
            int other = firstWithTarget(place, from, wanted.step);
            if (other >= 0)
                step = other;
        }
        Result r = new Result(kind, step);
        if (wanted != null && wanted.step == step) {
            r.place = wanted.place;
            r.expected = wanted.value;
            if (wanted.place == place)
                r.actual = value;
            else {
                r.actual = kind == Kind.REGISTER ? registers[wanted.place] : words.getOrDefault(wanted.place, 0L);
                if (!pcKnown || current == step) {
                    r.otherPlace = place;
                    r.otherValue = value;
                }
            }
        } else {
            r.place = place;
            r.expected = correct(kind, place, step);
            r.actual = value;
        }
        r.halfCycles = now - 1;
        return found(r);
    }

    /** The CPU did not jump, and the instruction behind the jump changes this place. */
    private boolean behindJumpChanges(Kind kind, int step, int place) {
        if (nextAddress(step) == behind(step) || pcStep > step && nextAddress(step) != behind(step) + CpuParts.WORD_BYTES)
            return false;
        long word = wordBehind(step);
        return kind == Kind.MEMORY ? CpuTrace.isStore(word) : CpuTrace.target(word) == place;
    }

    private long behind(int step) {
        return steps.get(step).getAddress() + CpuParts.WORD_BYTES;
    }

    private long wordBehind(int step) {
        return trace.getWords().getOrDefault(behind(step), 0L);
    }

    /**
     * The bits for the target register have another meaning in a store and a branch. If a CPU writes there, that is
     * the instruction that does it, so the kind of the instruction does not matter here.
     */
    private int firstWithTarget(int register, int from, int to) {
        for (int i = from; i < to; i++)
            if (steps.get(i).getDestinationField() == register)
                return i;
        return -1;
    }

    /** The value that the correct CPU has at this place after an instruction. */
    private long correct(Kind kind, int place, int step) {
        long value = 0;
        if (kind == Kind.MEMORY)
            for (Map.Entry<Long, Long> w : trace.getWords().entrySet())
                if (memory.indexOf(w.getKey()) == place)
                    value = w.getValue();
        for (Change c : kind == Kind.REGISTER ? registerChanges : memoryChanges)
            if (c.place == place && c.step <= step)
                value = c.value;
        return value;
    }

    private Result found(Result r) {
        if (firstDifference < 0)
            firstDifference = now;
        if (zeroStep >= 0 && registers[0] != 0 && steps.get(r.step).reads(0)) {
            r.zeroStep = zeroStep;
            r.zeroValue = registers[0];
        }
        return r;
    }

    private long pcMask() {
        int bits = parts.getPcBits();
        return pcScale > 1 || bits >= CpuParts.WORD_BITS ? WORD : (1L << bits) - 1;
    }

    private long nextAddress(int step) {
        return step + 1 < steps.size() ? steps.get(step + 1).getAddress() : -1;
    }

    private void comparePc() {
        long raw = parts.getPc();
        if (raw == lastPc || pipeline)
            return;
        lastPc = raw;
        if (pcResult != null) {
            if (pcAfterDifference++ < PIPELINE_DEPTH)
                cameBack |= raw * pcScale == (pcResult.expected & pcMask());
            return;
        }
        if (pcStep == steps.size() - 1)
            return;
        long pc = raw * pcScale;
        long behind = behind(pcStep);
        if (pcBetween && !pcWasEarly && leadKnown && now - pcBetweenSince >= shortest) {
            pcResult = didNotJump(pcStep);
        } else if (pc == (nextAddress(pcStep) & pcMask())) {
            if (!pcBetween && pcStep > 0)
                shortest = Math.min(shortest, now - arrival[pcStep]);
            pcStep++;
            pcBetween = false;
            arrival[pcStep] = now;
            progress();
        } else if (!pcBetween && pc == (behind & pcMask())) {
            pcBetween = true;
            pcBetweenSince = now;
        } else if (pcBetween && pc == (behind + CpuParts.WORD_BYTES & pcMask()))
            pcResult = didNotJump(pcStep);
        else {
            boolean previous = pcEarly && !pcBetween && pcStep > 0 && steps.get(pcStep - 1).isBranch()
                    && pc == (steps.get(pcStep - 1).getBranchTarget() & pcMask());
            Result r = new Result(Kind.PC, previous ? pcStep - 1 : pcStep);
            r.expected = nextAddress(r.step);
            r.actual = pc;
            r.halfCycles = now - 1;
            pcResult = found(r);
        }
    }

    private Result didNotJump(int step) {
        Result r = new Result(Kind.PC, step);
        r.expected = nextAddress(step);
        r.actual = behind(step);
        r.halfCycles = pcBetweenSince - 1;
        return found(r);
    }

    /** An instruction must be finished when the one after the next one starts. Otherwise its change is missing. */
    private void findMissing() {
        if (waitForPipeline > 0) {
            waitForPipeline--;
            if (waitForPipeline > 0)
                return;
            waited = true;
        }
        boolean mayBePipeline = !pipeline && !waited && !leadKnown;
        if (registerResult == null && nextRegister < registerChanges.size() && isOverdue(registerChanges.get(nextRegister))) {
            if (mayBePipeline)
                waitForPipeline = LOOK_BACK;
            else
                registerResult = missing(Kind.REGISTER, registerChanges.get(nextRegister));
        }
        while (memoryResult == null && nextMemory < memoryChanges.size() && isOverdue(memoryChanges.get(nextMemory))) {
            if (mayBePipeline) {
                waitForPipeline = LOOK_BACK;
                return;
            }
            if (!memoryChanges.get(nextMemory).optional)
                memoryResult = missing(Kind.MEMORY, memoryChanges.get(nextMemory));
            nextMemory++;
        }
    }

    private boolean isOverdue(Change c) {
        if (pipeline)
            return nextRegister > 0 && registerChanges.get(nextRegister - 1).step > c.step + PIPELINE_DEPTH;
        return pcStep >= c.step + 2;
    }

    private Result missing(Kind kind, Change c) {
        Result r = new Result(kind, c.step);
        r.missing = true;
        r.place = c.place;
        r.expected = c.value;
        r.actual = kind == Kind.REGISTER ? registers[c.place] : words.getOrDefault(c.place, 0L);
        r.halfCycles = pipeline ? now - 1 : arrival[c.step];
        return found(r);
    }

    private boolean isComplete() {
        return hasAllChanges() && (pipeline || pcStep == steps.size() - 1);
    }

    private boolean hasAllChanges() {
        int m = nextMemory;
        while (m < memoryChanges.size() && memoryChanges.get(m).optional)
            m++;
        return nextRegister == registerChanges.size() && m == memoryChanges.size();
    }

    private void stuck() {
        if (pipeline || pcStep == steps.size() - 1) {
            Change r = nextRegister < registerChanges.size() ? registerChanges.get(nextRegister) : null;
            Change m = nextMemory < memoryChanges.size() ? memoryChanges.get(nextMemory) : null;
            if (r != null && (m == null || r.step <= m.step))
                registerResult = missing(Kind.REGISTER, r);
            else
                memoryResult = missing(Kind.MEMORY, m);
        } else if (pcBetween)
            pcResult = didNotJump(pcStep);
        else {
            Result r = new Result(Kind.STUCK, pcStep);
            r.halfCycles = arrival[pcStep];
            pcResult = found(r);
        }
    }

    private Result earliest() {
        if (pipeline && registerResult != null && memoryResult == null && nextMemory < memoryChanges.size()) {
            // A store is done before a later instruction writes its register. So this one is missing.
            Change c = memoryChanges.get(nextMemory);
            if (!c.optional && c.step < registerResult.step)
                memoryResult = missing(Kind.MEMORY, c);
        }
        Result first = null;
        // A change that never came can be the reason for a jump to a wrong place.
        if (pcResult != null && registerResult == null && nextRegister < registerChanges.size() && registerChanges.get(nextRegister).step < pcResult.step)
            registerResult = missing(Kind.REGISTER, registerChanges.get(nextRegister));
        if (pcResult != null && memoryResult == null && nextMemory < memoryChanges.size() && !memoryChanges.get(nextMemory).optional && memoryChanges.get(nextMemory).step < pcResult.step)
            memoryResult = missing(Kind.MEMORY, memoryChanges.get(nextMemory));
        for (Result r : new Result[]{registerResult, memoryResult, pcResult})
            if (r != null && (first == null || r.step < first.step))
                first = r;
        return first;
    }

    private Result finish(Result r) {
        if (r.kind == Kind.MEMORY) {
            r.place *= CpuParts.WORD_BYTES;
            if (r.otherPlace >= 0)
                r.otherPlace *= CpuParts.WORD_BYTES;
        }
        r.pipeline = pipeline;
        r.pcAhead = pipeline || pcWasEarly;
        r.memoryCompared = memory != null;
        return r;
    }
}
