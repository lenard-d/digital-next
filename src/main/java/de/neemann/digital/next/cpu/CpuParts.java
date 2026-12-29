/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next.cpu;

import de.neemann.digital.core.Model;
import de.neemann.digital.core.Node;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.element.Element;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.flipflops.FlipflopD;
import de.neemann.digital.core.io.Button;
import de.neemann.digital.core.io.In;
import de.neemann.digital.core.memory.DataField;
import de.neemann.digital.core.memory.ProgramCounter;
import de.neemann.digital.core.memory.ProgramMemory;
import de.neemann.digital.core.memory.RAMInterface;
import de.neemann.digital.core.memory.RegisterFile;
import de.neemann.digital.core.memory.rom.ROMInterface;
import de.neemann.digital.core.wiring.Clock;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.library.LibraryInterface;
import de.neemann.digital.draw.model.ModelCreator;
import de.neemann.digital.draw.model.ModelEntry;
import de.neemann.digital.gui.components.graphics.GraphicCard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the parts of a CPU in any circuit, also inside of subcircuits: the registers, the program
 * counter, the memories and the clock.
 */
public final class CpuParts {
    /** The number of registers of RV32I */
    static final int REGISTERS = 32;
    static final int WORD_BITS = 32;
    static final int WORD_BYTES = 4;
    private static final int REGISTER_BITS = 5;
    private static final int BYTE_BITS = 8;
    /** Fewer labelled registers are something else. */
    private static final int MIN_LABELLED = 8;
    /** Half clock cycles to watch which register counts the instructions. A multi cycle CPU needs some for each. */
    private static final int WATCH_HALF_CYCLES = 80;
    /** Half clock cycles to see if the program counter counts words. Some CPUs need many for one instruction. */
    private static final int WATCH_PC_HALF_CYCLES = 1000;
    /** Half clock cycles to wait for a register with the label PC after another one counts. */
    private static final int PC_LABEL_LATER = 12;
    private static final long NOP = 0x13;

    private static final Pattern REGISTER_LABEL = Pattern.compile("(?:x|r|reg|register)?[ _-]?(\\d{1,2})", Pattern.CASE_INSENSITIVE);
    private static final List<String> ABI_NAMES = Arrays.asList(
            "zero", "ra", "sp", "gp", "tp", "t0", "t1", "t2", "s0", "s1", "a0", "a1", "a2", "a3", "a4", "a5", "a6", "a7",
            "s2", "s3", "s4", "s5", "s6", "s7", "s8", "s9", "s10", "s11", "t3", "t4", "t5", "t6");
    private static final Pattern PC_NAME = Pattern.compile("(^|[^a-z])pc([^a-z]|$)|program.?counter|befehlsz", Pattern.CASE_INSENSITIVE);
    /** Only this. A copy in a pipeline has a longer label, for example PC_ID. */
    private static final Pattern PC_LABEL = Pattern.compile("pc|program.?counter|befehlsz(ä|ae)hler", Pattern.CASE_INSENSITIVE);
    private static final Pattern PROGRAM_NAME = Pattern.compile("ins|prog|befehl|code|text|rom", Pattern.CASE_INSENSITIVE);
    private static final Pattern DATA_NAME = Pattern.compile("dat|ram|dmem", Pattern.CASE_INSENSITIVE);
    private static final Pattern REGISTERS_NAME = Pattern.compile("reg", Pattern.CASE_INSENSITIVE);
    private static final Pattern CLOCK_NAME = Pattern.compile("clk|clock|takt|^c$", Pattern.CASE_INSENSITIVE);

    /**
     * What a part is for
     */
    public enum Role {
        /** The registers x0 to x31 */
        REGISTERS,
        /** The program counter */
        PC,
        /** The memory with the program */
        PROGRAM,
        /** The memory for load and store. The only one that can be missing. */
        MEMORY,
        /** The clock */
        CLOCK
    }

    /**
     * A part, or a group of parts, that can have a role
     */
    public static final class Part {
        private final String id;
        private final String name;
        private final String place;
        private final List<ModelEntry> entries;
        /** Only for labelled registers: number to register. */
        private Map<Integer, ObservableValue> labelled;

        private Part(String id, String name, String place, List<ModelEntry> entries) {
            this.id = id;
            this.name = name;
            this.place = place;
            this.entries = entries;
        }

        /**
         * @return names the part in the file. It does not change when other parts are added.
         */
        public String getId() {
            return id;
        }

        /**
         * @return the label of the part, or the name of its element
         */
        public String getName() {
            return name;
        }

        /**
         * @return the subcircuit that contains the part, empty if it is in the circuit itself
         */
        public String getPlace() {
            return place;
        }

        /**
         * @return the number of elements
         */
        public int getCount() {
            return entries.size();
        }

        private <T> T element(Class<T> type) {
            return type.cast(entries.get(0).getElement());
        }

        /** Of a register: the value it holds. */
        private ObservableValue output() {
            return entries.get(0).getIoState().getOutput(0);
        }

        /** A smaller number is a better name for a program counter. */
        private int pcRank() {
            return PC_LABEL.matcher(name).matches() || PC_LABEL.matcher(place).matches() ? 0 : matches(PC_NAME) ? 1 : 2;
        }

        private boolean matches(Pattern pattern) {
            return pattern.matcher(name).find() || pattern.matcher(place).find();
        }
    }

    private final Circuit circuit;
    private final LibraryInterface library;
    private final EnumMap<Role, LinkedHashMap<String, Part>> candidates = new EnumMap<>(Role.class);
    private final Model model;
    private final EnumMap<Role, Part> chosen = new EnumMap<>(Role.class);

    /**
     * Finds the parts
     *
     * @param circuit the circuit
     * @param library the library
     * @return the parts. The caller closes the model.
     * @throws Exception if the circuit has an error
     */
    public static CpuParts create(Circuit circuit, LibraryInterface library) throws Exception {
        ModelCreator creator = new ModelCreator(circuit, library);
        return new CpuParts(circuit, library, creator, creator.createModel(false));
    }

    /**
     * Finds the parts in a model that exists already
     *
     * @param circuit the circuit
     * @param library the library
     * @param creator the creator of the model
     * @param model   the model, not yet initialized
     */
    public CpuParts(Circuit circuit, LibraryInterface library, ModelCreator creator, Model model) {
        this.circuit = circuit;
        this.library = library;
        this.model = model;
        for (Role r : Role.values())
            candidates.put(r, new LinkedHashMap<>());

        HashMap<String, Integer> used = new HashMap<>();
        LinkedHashMap<String, ArrayList<Part>> registers = new LinkedHashMap<>();
        LinkedHashMap<String, ArrayList<Part>> bytes = new LinkedHashMap<>();
        for (ModelEntry e : creator) {
            Part p = part(e, used);
            Element el = e.getElement();
            if (el instanceof Clock || el instanceof Button || el instanceof In && e.getVisualElement().getElementAttributes().getBits() == 1)
                add(Role.CLOCK, p);
            if (el instanceof ProgramCounter || el instanceof FlipflopD) {
                add(Role.PC, p);
                if (p.output().getBits() == WORD_BITS && registerNumber(p) >= 0)
                    registers.computeIfAbsent(p.place, k -> new ArrayList<>()).add(p);
            }
            if (el instanceof GraphicCard)
                continue;
            if (el instanceof ProgramMemory && ((ProgramMemory) el).getDataBits() == WORD_BITS && !(el instanceof RegisterFile))
                add(Role.PROGRAM, p);
            if (el instanceof RAMInterface && !(el instanceof ROMInterface))
                addRam(p, bytes);
        }
        for (Map.Entry<String, ArrayList<Part>> e : registers.entrySet())
            addLabelledRegisters(e.getKey(), e.getValue());
        for (Map.Entry<String, ArrayList<Part>> e : bytes.entrySet())
            addByteMemory(e.getValue());
    }

    private static Part part(ModelEntry e, HashMap<String, Integer> used) {
        VisualElement ve = e.getVisualElement();
        VisualElement outer = e.getContainingVisualElement();
        String label = ve.getElementAttributes().getLabel().trim();
        String place = outer == null || outer == ve ? "" : nameOf(outer);
        String key = place + "/" + ve.getElementName() + ":" + label;
        int number = used.merge(key, 1, Integer::sum);
        return new Part(number == 1 ? key : key + "#" + number, nameOf(ve), place, new ArrayList<>(Arrays.asList(e)));
    }

    private static String nameOf(VisualElement ve) {
        String label = ve.getElementAttributes().getLabel().trim();
        return label.isEmpty() ? ve.getElementName().replaceAll("\\.dig$", "") : label;
    }

    private void add(Role role, Part part) {
        candidates.get(role).put(part.id, part);
    }

    private void addRam(Part p, Map<String, ArrayList<Part>> bytes) {
        RAMInterface ram = p.element(RAMInterface.class);
        if (ram.getDataBits() == WORD_BITS && ram.getAddrBits() == REGISTER_BITS)
            add(Role.REGISTERS, p);
        if (ram instanceof RegisterFile)
            return;
        if (ram.getDataBits() == WORD_BITS)
            add(Role.MEMORY, p);
        else if (ram.getDataBits() == BYTE_BITS)
            bytes.computeIfAbsent(p.place + "/" + ram.getAddrBits(), k -> new ArrayList<>()).add(p);
    }

    private static int registerNumber(Part p) {
        String label = p.entries.get(0).getVisualElement().getElementAttributes().getLabel().trim();
        Matcher m = REGISTER_LABEL.matcher(label);
        if (m.matches()) {
            int n = Integer.parseInt(m.group(1));
            return n < REGISTERS ? n : -1;
        }
        String name = label.toLowerCase(Locale.ROOT);
        return name.equals("fp") ? BYTE_BITS : ABI_NAMES.indexOf(name);
    }

    private void addLabelledRegisters(String place, List<Part> parts) {
        HashMap<Integer, ObservableValue> labelled = new HashMap<>();
        ArrayList<ModelEntry> entries = new ArrayList<>();
        for (Part p : parts)
            if (labelled.putIfAbsent(registerNumber(p), p.output()) == null)
                entries.add(p.entries.get(0));
        if (labelled.size() < MIN_LABELLED)
            return;
        // Then they are no program counter.
        for (Part p : parts)
            candidates.get(Role.PC).remove(p.id);
        Part group = new Part(place + "/labelled", "x0-x31", place, entries);
        group.labelled = labelled;
        add(Role.REGISTERS, group);
    }

    /** Four memories of one byte each. Their labels must tell their order, so that no wrong order gives a false alarm. */
    private void addByteMemory(List<Part> parts) {
        if (parts.size() != WORD_BYTES)
            return;
        Pattern number = Pattern.compile("\\d+");
        HashMap<Part, Integer> order = new HashMap<>();
        for (Part p : parts) {
            Matcher m = number.matcher(p.name);
            if (!m.find() || order.containsValue(Integer.parseInt(m.group())))
                return;
            order.put(p, Integer.parseInt(m.group()));
        }
        parts.sort(Comparator.comparing(order::get));
        ArrayList<ModelEntry> entries = new ArrayList<>();
        for (Part p : parts)
            entries.add(p.entries.get(0));
        add(Role.MEMORY, new Part(parts.get(0).id + "+bytes", parts.get(0).name + " - " + parts.get(WORD_BYTES - 1).name, parts.get(0).place, entries));
    }

    /**
     * @param role the role
     * @return the parts that can have this role
     */
    public Collection<Part> getCandidates(Role role) {
        return candidates.get(role).values();
    }

    /**
     * @param role the role
     * @return the part, null if there is none
     */
    public Part getChosen(Role role) {
        return chosen.get(role);
    }

    /**
     * @return the model
     */
    public Model getModel() {
        return model;
    }

    /**
     * Chooses the part of each role
     *
     * @param ids the ids of parts. Roles that are missing here, or that name a part that is gone, are
     *            guessed. An empty id for the memory means: do not compare the memory.
     */
    public void choose(Map<Role, String> ids) {
        chosen.clear();
        for (Role role : new Role[]{Role.REGISTERS, Role.CLOCK, Role.PROGRAM, Role.PC, Role.MEMORY}) {
            String id = ids.get(role);
            Part p = id == null ? null : candidates.get(role).get(id);
            if (p == null && !(role == Role.MEMORY && "".equals(id)))
                p = guess(role);
            if (p != null)
                chosen.put(role, p);
        }
    }

    private Part guess(Role role) {
        ArrayList<Part> parts = new ArrayList<>(candidates.get(role).values());
        switch (role) {
            case REGISTERS:
                return best(parts, p -> p.entries.get(0).getElement() instanceof RegisterFile ? 0
                        : p.labelled != null ? 1 : p.matches(REGISTERS_NAME) ? 2 : 3);
            case CLOCK:
                return best(parts, p -> (p.entries.get(0).getElement() instanceof Clock ? 0 : p.matches(CLOCK_NAME) ? 2 : 9)
                        + (p.matches(CLOCK_NAME) ? 0 : 1));
            case PROGRAM:
                parts.remove(chosen.get(Role.REGISTERS));
                return best(parts, p -> p.element(ProgramMemory.class).isProgramMemory() ? 0
                        : (p.entries.get(0).getElement() instanceof ROMInterface ? 1 : 3) + (p.matches(PROGRAM_NAME) ? 0 : 1));
            case PC:
                for (Part p : parts)
                    if (p.entries.get(0).getElement() instanceof ProgramCounter && p.element(ProgramCounter.class).isProgramCounter())
                        return p;
                Part counting = findCounting();
                return counting != null ? counting : best(parts, p -> p.matches(PC_NAME) ? 0 : 9);
            default:
                Part program = chosen.get(Role.PROGRAM);
                parts.remove(chosen.get(Role.REGISTERS));
                boolean shared = parts.remove(program);
                parts.removeIf(this::isCopyOfRegisters);
                Part memory = best(parts, p -> p.matches(DATA_NAME) ? 0 : 1);
                return memory == null && shared ? program : memory;
        }
    }

    /** Registers in a RAM with one read port need two RAMs. The second one is no data memory, unless its label says so. */
    private boolean isCopyOfRegisters(Part p) {
        Part registers = chosen.get(Role.REGISTERS);
        if (registers == null || !candidates.get(Role.REGISTERS).containsKey(p.id))
            return false;
        VisualElement copy = p.entries.get(0).getVisualElement();
        return p.place.equals(registers.place)
                && copy.getElementName().equals(registers.entries.get(0).getVisualElement().getElementName())
                && (copy.getElementAttributes().getLabel().trim().isEmpty() || !p.matches(DATA_NAME));
    }

    /** A rank of 9 or more means: this is not it. The first part with the best rank wins. */
    private static Part best(List<Part> parts, ToIntFunction<Part> rank) {
        return parts.stream().filter(p -> rank.applyAsInt(p) < 9).min(Comparator.comparingInt(rank)).orElse(null);
    }

    /**
     * Runs a program that does nothing and looks which register shows 0, 4, 8, 12. The program
     * counter often has no label, and in a pipeline copies of it follow later.
     */
    private Part findCounting() {
        Part found = withoutProgram(CpuParts::counting);
        return found == null ? null : candidates.get(Role.PC).get(found.id);
    }

    /**
     * @return true if the program counter counts words, not bytes. The comparison must know it before it starts: a
     * jump to address 16 and the word 4 look the same.
     */
    boolean countsWords() {
        Part pc = chosen.get(Role.PC);
        return pc != null && Boolean.TRUE.equals(withoutProgram(probe -> {
            Map<Part, ArrayList<Long>> seen = Collections.singletonMap(probe.candidates.get(Role.PC).get(pc.id), new ArrayList<>());
            for (int i = 0; i < WATCH_PC_HALF_CYCLES && probe.model.isRunning() && seen.values().iterator().next().size() < WORD_BYTES; i++) {
                watch(seen);
                probe.halfCycle();
            }
            return counting(seen, 1) != null;
        }));
    }

    /** Runs the circuit with empty instructions in a model of its own. Null if that is not possible. */
    private <T> T withoutProgram(Function<CpuParts, T> watcher) {
        if (chosen.get(Role.CLOCK) == null || chosen.get(Role.PROGRAM) == null)
            return null;
        CpuParts probe = null;
        try {
            probe = create(circuit, library);
            for (Role r : new Role[]{Role.CLOCK, Role.PROGRAM})
                probe.chosen.put(r, probe.candidates.get(r).get(chosen.get(r).id));
            DataField nops = new DataField(REGISTERS);
            for (int i = 0; i < REGISTERS; i++)
                nops.setData(i, NOP);
            probe.chosen.get(Role.PROGRAM).element(ProgramMemory.class).setProgramMemory(nops);
            probe.model.init();
            return watcher.apply(probe);
        } catch (Exception e) {
            return null; // the comparison itself reports the error
        } finally {
            if (probe != null)
                probe.model.close();
        }
    }

    private static void watch(Map<Part, ArrayList<Long>> seen) {
        for (Map.Entry<Part, ArrayList<Long>> e : seen.entrySet()) {
            long v = e.getKey().output().getValue();
            ArrayList<Long> values = e.getValue();
            if (values.isEmpty() || values.get(values.size() - 1) != v)
                values.add(v);
        }
    }

    private Part counting() {
        LinkedHashMap<Part, ArrayList<Long>> seen = new LinkedHashMap<>();
        for (Part p : getCandidates(Role.PC))
            seen.put(p, new ArrayList<>());
        Part first = null;
        int since = 0;
        for (int i = 0; i < WATCH_HALF_CYCLES && model.isRunning(); i++) {
            watch(seen);
            // The one that is there first is the program counter, copies in a pipeline follow.
            Part bytes = counting(seen, WORD_BYTES);
            if (bytes != null && first == null) {
                first = bytes;
                since = i;
            }
            // A register with the label PC wins, also if a copy or the next address counts a little earlier.
            if (bytes != null && bytes.pcRank() == 0)
                return bytes;
            if (first != null && i > since + PC_LABEL_LATER)
                return first;
            halfCycle();
        }
        if (first != null)
            return first;
        // A program counter that counts words looks like a counter of clock cycles.
        return counting(seen, 1);
    }

    private static Part counting(Map<Part, ArrayList<Long>> seen, long step) {
        List<Long> start = Arrays.asList(0L, step, 2 * step, 3 * step);
        ArrayList<Part> found = new ArrayList<>();
        for (Map.Entry<Part, ArrayList<Long>> e : seen.entrySet())
            if (e.getValue().size() >= start.size() && e.getValue().subList(0, start.size()).equals(start))
                found.add(e.getKey());
        return best(found, Part::pcRank);
    }

    /**
     * Puts the program into the memories. Call it before the model starts.
     *
     * @param trace the trace
     * @throws CpuProblem if the program does not fit
     */
    public void load(CpuTrace trace) throws CpuProblem {
        for (Role r : Role.values())
            if (r != Role.MEMORY && chosen.get(r) == null)
                throw new CpuProblem("missing" + r.name().charAt(0) + r.name().substring(1).toLowerCase(Locale.ROOT));

        Part program = chosen.get(Role.PROGRAM);
        long size = 1L << program.entries.get(0).getVisualElement().getElementAttributes().get(Keys.ADDR_BITS);
        long needed = 0;
        for (CpuTrace.Step s : trace.getSteps())
            needed = Math.max(needed, s.getAddress() / WORD_BYTES + 1);
        if (needed > size)
            throw new CpuProblem("programTooLarge", needed, size);
        DataField code = new DataField((int) Math.min(size, trace.getWords().size()));
        for (Map.Entry<Long, Long> w : trace.getWords().entrySet())
            if (w.getKey() / WORD_BYTES < size)
                code.setData((int) (w.getKey() / WORD_BYTES), w.getValue());
        program.element(ProgramMemory.class).setProgramMemory(code);

        DataMemory memory = getMemory();
        if (memory != null && chosen.get(Role.MEMORY) != program)
            for (Map.Entry<Long, Long> w : trace.getWords().entrySet())
                memory.setWord(w.getKey(), w.getValue());
    }

    /**
     * Sets all registers to 0. Call it after the start of the model: while Digital starts a circuit, its wires have
     * random values, and registers that store at the falling edge can take one.
     */
    public void clearRegisters() {
        Part p = chosen.get(Role.REGISTERS);
        if (p.labelled != null)
            return;
        DataField field = p.element(RAMInterface.class).getMemory();
        for (int i = 0; i < REGISTERS; i++)
            field.setData(i, 0);
        model.modify(() -> p.element(Node.class).hasChanged());
    }

    /**
     * Changes the clock from 0 to 1 or back and calculates the circuit
     */
    public void halfCycle() {
        ObservableValue c = chosen.get(Role.CLOCK).output();
        model.modify(() -> c.setBool(!c.getBool()));
    }

    /**
     * @param number the number of a register
     * @return true if the CPU has this register
     */
    boolean hasRegister(int number) {
        Part p = chosen.get(Role.REGISTERS);
        return p.labelled == null || p.labelled.containsKey(number);
    }

    /**
     * @param number the number of a register
     * @return the value it holds, 0 if it is missing
     */
    long getRegister(int number) {
        Part p = chosen.get(Role.REGISTERS);
        if (p.labelled == null)
            return p.element(RAMInterface.class).getMemory().getDataWord(number);
        ObservableValue r = p.labelled.get(number);
        return r == null ? 0 : r.getValue();
    }

    /**
     * Finds the elements that hold a wrong value. These are the elements that the comparison reads, so another one
     * with the same label is never in the answer.
     *
     * @param kind      what is different
     * @param place     the number of the register
     * @param wrongBits the bits that are different
     * @return the elements, empty if the place is not known
     */
    public List<ModelEntry> holding(CpuComparison.Kind kind, long place, long wrongBits) {
        ArrayList<ModelEntry> found = new ArrayList<>();
        switch (kind) {
            case PC:
                found.addAll(chosen.get(Role.PC).entries);
                break;
            case REGISTER:
                Part registers = chosen.get(Role.REGISTERS);
                for (ModelEntry e : registers.entries)
                    if (registers.labelled == null || e.getIoState().getOutput(0) == registers.labelled.get((int) place))
                        found.add(e);
                break;
            case MEMORY:
                List<ModelEntry> memories = chosen.get(Role.MEMORY).entries;
                for (int i = 0; i < memories.size(); i++)
                    if (memories.size() == 1 || (wrongBits >> BYTE_BITS * i & 0xff) != 0)
                        found.add(memories.get(i));
                break;
            default: // a CPU that does not go on has no wrong value
        }
        return found;
    }

    /**
     * @return the value of the program counter as the circuit holds it
     */
    long getPc() {
        return chosen.get(Role.PC).output().getValue();
    }

    /**
     * @return the width of the program counter
     */
    int getPcBits() {
        return chosen.get(Role.PC).output().getBits();
    }

    /**
     * @return the memory for load and store, null if it is not compared
     */
    DataMemory getMemory() {
        Part p = chosen.get(Role.MEMORY);
        return p == null ? null : new DataMemory(p);
    }

    /**
     * The memory as words: one RAM with 32 bits or four with 8 bits.
     */
    static final class DataMemory {
        private final DataField[] fields;
        private final int size;

        private DataMemory(Part part) {
            fields = new DataField[part.entries.size()];
            for (int i = 0; i < fields.length; i++)
                fields[i] = ((RAMInterface) part.entries.get(i).getElement()).getMemory();
            size = part.element(RAMInterface.class).getSize();
        }

        /**
         * @return the number of bytes
         */
        long getBytes() {
            return (long) size * WORD_BYTES;
        }

        /**
         * Small circuits ignore the high bits of an address.
         *
         * @param address a byte address
         * @return the number of its word in the RAM
         */
        int indexOf(long address) {
            return (int) (address / WORD_BYTES & size - 1);
        }

        /**
         * @param index the number of a word
         * @return the word
         */
        long getWord(int index) {
            if (fields.length == 1)
                return fields[0].getDataWord(index);
            long w = 0;
            for (int i = 0; i < fields.length; i++)
                w |= fields[i].getDataWord(index) << BYTE_BITS * i;
            return w;
        }

        private void setWord(long address, long word) {
            if (fields.length == 1)
                fields[0].setData(indexOf(address), word);
            else
                for (int i = 0; i < fields.length; i++)
                    fields[i].setData(indexOf(address), word >> BYTE_BITS * i & 0xff);
        }

        /**
         * @param listener is told the number of each word that changes
         */
        void addListener(DataField.DataListener listener) {
            for (DataField f : fields)
                f.addListener(listener);
        }
    }
}
