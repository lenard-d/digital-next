/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next.cpu;

import de.neemann.digital.core.arithmetic.BarrelShifterMode;
import de.neemann.digital.core.arithmetic.LeftRightFormat;
import de.neemann.digital.core.element.Key;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.element.PinDescription;
import de.neemann.digital.core.element.Rotation;
import de.neemann.digital.core.memory.DataField;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.GraphicMinMax;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.library.ElementLibrary;
import de.neemann.digital.draw.shapes.ShapeFactory;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Builds RV32I processors as circuits for the tests: with one cycle for each instruction, with several, and as a
 * pipeline. Named tunnels connect the parts. Each {@link Fault} is one mistake that a student can make.
 */
public final class RiscvCpu {
    public enum Kind {
        /** One instruction in each clock cycle */
        SINGLE,
        /** Fetch, then execute. The program counter shows the next instruction while one executes. */
        MULTI_EARLY,
        /** Fetch, then execute. The program counter changes at the end of the instruction. */
        MULTI_LATE,
        /** Five stages with forwarding. A taken branch throws two instructions away. */
        PIPELINE,
        /** Three stages: fetch, execute, write back. A taken branch throws one instruction away. */
        SHORT_PIPELINE;

        boolean isPipeline() {
            return this == PIPELINE || this == SHORT_PIPELINE;
        }
    }

    public enum Option {
        /** x0 to x31 are single registers with labels */
        SINGLE_REGISTERS,
        /** The data memory has four RAMs with 8 bits */
        BYTE_RAMS,
        /** The registers store at the falling edge, half a cycle before the program counter of the next cycle */
        REGISTERS_AT_FALLING_EDGE,
        /** The program counter counts words, not bytes */
        WORD_PC,
        /** Writes to x0 are stored, but x0 always reads as 0 */
        X0_READS_ZERO,
        /** The program is in an EEPROM, not in a ROM */
        PROGRAM_IN_EEPROM,
        /** Two RAMs without a label hold the registers, one for each read port */
        REGISTERS_IN_TWO_RAMS,
        /** A register without a label holds the next address and counts earlier than the program counter */
        NEXT_ADDRESS_REGISTER,
        /** The registers are in a RAM, and the data memory is as small as they are */
        SMALL_DATA_MEMORY
    }

    public enum Fault {
        SUB_ADDS, SLT_UNSIGNED, SLTU_SIGNED, XOR_IS_OR, SRA_LOGICAL, SHIFT_AMOUNT_4_BITS, ADDI_SUBTRACTS,
        IMMEDIATE_ZERO_EXTENDED, STORE_IMMEDIATE_WRONG, LUI_SHIFTED, AUIPC_WITHOUT_PC,
        X0_WRITABLE, SECOND_PORT_WRONG, REGISTERS_SWAPPED, WRITE_REGISTER_WRONG,
        BLT_UNSIGNED, BGE_IS_GREATER, BNE_IS_BEQ, BRANCH_NEVER, BRANCH_ALWAYS, BRANCH_OFFSET, BLTU_SIGNED,
        STORE_BYTE_WRITES_WORD, STORE_BYTE_WRONG_PLACE, STORE_NEVER, STORE_HALF_IS_BYTE,
        LOAD_BYTE_UNSIGNED, LOAD_BYTE_ALWAYS_LOWEST, LOAD_HALF_UNSIGNED, LOAD_RESULT_IS_ADDRESS,
        JAL_LINK_IS_PC, JAL_NO_LINK, JALR_USES_PC, STORE_WRITES_REGISTER, BRANCH_WRITES_REGISTER,
        PC_STUCK, NO_FORWARDING, NO_FLUSH, NO_STALL
    }

    private static final int GRID = 20;
    private static final int SHEET_WIDTH = 2600;

    private final Circuit circuit = new Circuit();
    private final ElementLibrary library = new ElementLibrary();
    private final ShapeFactory shapes = new ShapeFactory(library);
    private final Kind kind;
    private final Set<Option> options;
    private final Fault fault;
    private int x;
    private int y;
    private int rowHeight;
    private int names;

    private RiscvCpu(Kind kind, Fault fault, Set<Option> options) {
        this.kind = kind;
        this.fault = fault;
        this.options = options;
    }

    public static Circuit create(Kind kind, Fault fault, Option... options) {
        EnumSet<Option> set = EnumSet.noneOf(Option.class);
        for (Option o : options)
            set.add(o);
        return new RiscvCpu(kind, fault, set).build();
    }

    private boolean has(Fault f) {
        return fault == f;
    }

    // ---------- parts ----------

    /** Attributes and pins of one part. */
    private final class Part {
        private final VisualElement element;
        private final HashMap<String, String> nets = new HashMap<>();

        private Part(String name) {
            element = new VisualElement(name).setShapeFactory(shapes);
        }

        private <V> Part set(Key<V> key, V value) {
            element.setAttribute(key, value);
            return this;
        }

        private Part pin(String name, String net) {
            nets.put(name, net);
            return this;
        }

        /** Places the part, with a tunnel for each connected pin. */
        private void place() {
            GraphicMinMax box = new GraphicMinMax();
            element.drawTo(box, null);
            for (Pin p : element.getPins())
                box.check(p.getPos());
            int width = grid(box.getMax().x - box.getMin().x) + 13 * GRID;
            int height = grid(box.getMax().y - box.getMin().y) + 4 * GRID;
            if (x + width > SHEET_WIDTH) {
                x = 0;
                y += rowHeight;
                rowHeight = 0;
            }
            element.setPos(new Vector(x + 6 * GRID - grid(box.getMin().x), y + 2 * GRID - grid(box.getMin().y)));
            circuit.add(element);
            int left = Integer.MAX_VALUE;
            for (Pin p : element.getPins())
                left = Math.min(left, p.getPos().x);
            for (Pin p : element.getPins()) {
                String net = nets.remove(p.getName());
                if (net == null)
                    continue;
                Vector at = p.getPos();
                boolean output = p.getDirection() != PinDescription.Direction.input;
                boolean below = !output && at.x > left;
                Vector to = below ? at.add(0, GRID) : at.add(output ? GRID : -GRID, 0);
                circuit.add(new Wire(at, to));
                circuit.add(new VisualElement("Tunnel").setShapeFactory(shapes)
                        .setAttribute(Keys.NETNAME, net)
                        .setAttribute(Keys.ROTATE, new Rotation(output ? 0 : below ? 3 : 2))
                        .setPos(to));
            }
            if (!nets.isEmpty())
                throw new IllegalStateException(element.getElementName() + " has no pin " + nets);
            x += width;
            rowHeight = Math.max(rowHeight, height);
        }

        private int grid(int v) {
            return Math.floorDiv(v + GRID - 1, GRID) * GRID;
        }
    }

    private Part part(String name) {
        return new Part(name);
    }

    private String fresh() {
        return "n" + ++names;
    }

    private void section(String title) {
        x = 0;
        y += rowHeight + 2 * GRID;
        rowHeight = 0;
        circuit.add(new VisualElement("Text").setShapeFactory(shapes).setAttribute(Keys.DESCRIPTION, title).setPos(new Vector(0, y)));
        y += GRID;
    }

    private String constant(int bits, long value) {
        String out = fresh();
        part("Const").set(Keys.BITS, bits).set(Keys.VALUE, value).pin("out", out).place();
        return out;
    }

    /** The name of a splitter pin, see Splitter.Port. */
    private static String pinName(int from, int bits) {
        return bits == 1 ? "" + from : from + (bits == 2 ? "," : "-") + (from + bits - 1);
    }

    /** @param range the bits to take, for example "7-11" or "31" */
    private String split(String in, int bits, String range) {
        String[] limits = range.split("-");
        int from = Integer.parseInt(limits[0]);
        int to = Integer.parseInt(limits[limits.length - 1]);
        String out = fresh();
        part("Splitter").set(Keys.INPUT_SPLIT, "" + bits).set(Keys.OUTPUT_SPLIT, from + "-" + to)
                .pin(pinName(0, bits), in).pin(pinName(from, to - from + 1), out).place();
        return out;
    }

    /** Puts bits together, the lowest first: width, net, width, net ... */
    private String join(Object... widthsAndNets) {
        StringBuilder widths = new StringBuilder();
        int bits = 0;
        Part p = part("Splitter");
        for (int i = 0; i < widthsAndNets.length; i += 2) {
            int w = (Integer) widthsAndNets[i];
            widths.append(i == 0 ? "" : ",").append(w);
            p.pin(pinName(bits, w), (String) widthsAndNets[i + 1]);
            bits += w;
        }
        String out = fresh();
        p.set(Keys.INPUT_SPLIT, widths.toString()).set(Keys.OUTPUT_SPLIT, "" + bits).pin(pinName(0, bits), out).place();
        return out;
    }

    private String extend(String in, int from, boolean signed) {
        if (!signed)
            return join(from, in, 32 - from, constant(32 - from, 0));
        String out = fresh();
        part("BitExtender").set(Keys.INPUT_BITS, from).set(Keys.OUTPUT_BITS, 32).pin("in", in).pin("out", out).place();
        return out;
    }

    private String gate(String name, int bits, String... in) {
        String out = fresh();
        Part p = part(name).set(Keys.BITS, bits).set(Keys.INPUT_COUNT, in.length).set(Keys.WIDE_SHAPE, true).pin("out", out);
        for (int i = 0; i < in.length; i++)
            p.pin("In_" + (i + 1), in[i]);
        p.place();
        return out;
    }

    private String and(String... in) {
        return gate("And", 1, in);
    }

    private String or(String... in) {
        return gate("Or", 1, in);
    }

    private String not(String in, int bits) {
        String out = fresh();
        part("Not").set(Keys.BITS, bits).set(Keys.WIDE_SHAPE, true).pin("in", in).pin("out", out).place();
        return out;
    }

    private String arithmetic(String name, String a, String b) {
        String out = fresh();
        part(name).set(Keys.BITS, 32).pin("a", a).pin("b", b).pin("c_i", constant(1, 0)).pin("s", out).place();
        return out;
    }

    private String add(String a, String b) {
        return arithmetic("Add", a, b);
    }

    private String mux(String select, int bits, String... in) {
        String out = fresh();
        Part p = part("Multiplexer").set(Keys.BITS, bits).set(Keys.SELECTOR_BITS, Integer.numberOfTrailingZeros(in.length)).pin("sel", select).pin("out", out);
        for (int i = 0; i < in.length; i++)
            p.pin("in_" + i, in[i]);
        p.place();
        return out;
    }

    private String[] compare(String a, String b, int bits, boolean signed) {
        String[] out = {fresh(), fresh(), fresh()};
        part("Comparator").set(Keys.BITS, bits).set(Keys.SIGNED, signed).pin("a", a).pin("b", b)
                .pin("<", out[0]).pin("=", out[1]).pin(">", out[2]).place();
        return out;
    }

    private String shift(String in, String amount, boolean left, boolean arithmetic) {
        String out = fresh();
        part("BarrelShifter").set(Keys.BITS, 32).set(Keys.DIRECTION, left ? LeftRightFormat.left : LeftRightFormat.right)
                .set(Keys.BARREL_SHIFTER_MODE, arithmetic ? BarrelShifterMode.arithmetic : BarrelShifterMode.logical)
                .pin("in", in).pin("shift", join(5, amount, 1, "zero")).pin("out", out).place();
        return out;
    }

    private String register(String label, int bits, String in, String enable) {
        String out = fresh();
        register(label, bits, in, enable, "clk", out);
        return out;
    }

    private void register(String label, int bits, String in, String enable, String clock, String out) {
        part("Register").set(Keys.LABEL, label).set(Keys.VALUE_IS_PROBE, !label.isEmpty()).set(Keys.BITS, bits).pin("D", in).pin("C", clock).pin("en", enable).pin("Q", out).place();
    }

    /** Between two stages that only the long pipeline has. */
    private String stage(String net, int bits, String keep, String clear) {
        return kind == Kind.PIPELINE ? pipelineRegister(net, bits, keep, clear) : net;
    }

    /** After the first and before the last stage of a pipeline. In the other processors both stages are the same. */
    private String outerStage(String net, int bits, String keep, String clear) {
        return kind.isPipeline() ? pipelineRegister(net, bits, keep, clear) : net;
    }

    private String pipelineRegister(String net, int bits, String keep, String clear) {
        String in = clear == null ? net : mux(clear, bits, net, constant(bits, 0));
        return register("", bits, in, clear == null || keep.equals("one") ? keep : or(keep, clear));
    }

    // ---------- processor ----------

    private Circuit build() {
        boolean pipeline = kind == Kind.PIPELINE;
        boolean multi = kind == Kind.MULTI_EARLY || kind == Kind.MULTI_LATE;

        section("Clock");
        part("Clock").set(Keys.LABEL, "clk").pin("C", "clk").place();
        part("Const").set(Keys.BITS, 1).set(Keys.VALUE, 1L).pin("out", "one").place();
        part("Const").set(Keys.BITS, 1).set(Keys.VALUE, 0L).pin("out", "zero").place();
        part("Const").set(Keys.BITS, 32).set(Keys.VALUE, 0L).pin("out", "zeros").place();
        part("Not").pin("in", "clk").pin("out", "clkFalling").place();
        String fetch = "one";
        String execute = "one";
        if (multi) {
            part("Not").pin("in", "phase").pin("out", "fetch").place();
            register("", 1, "fetch", "one", "clk", "phase");
            fetch = "fetch";
            execute = "phase";
        }

        section("Fetch: program counter and program memory");
        String go = pipeline ? "go" : "one";
        String pcEnable = kind == Kind.MULTI_EARLY ? or("fetch", "jump") : kind == Kind.MULTI_LATE ? execute : go;
        if (has(Fault.PC_STUCK))
            pcEnable = "zero";
        if (options.contains(Option.WORD_PC)) {
            register("", 30, split("pcNext", 32, "2-31"), pcEnable, "clk", "pcWords");
            part("Splitter").set(Keys.INPUT_SPLIT, "2,30").set(Keys.OUTPUT_SPLIT, "32").pin("0,1", constant(2, 0)).pin("2-31", "pcWords").pin("0-31", "pc").place();
        } else
            register(kind.isPipeline() ? "" : "PC", 32, "pcNext", pcEnable, "clk", "pc");
        String behind = add("pc", constant(32, 4));
        if (options.contains(Option.NEXT_ADDRESS_REGISTER))
            register("", 32, behind, multi ? fetch : go);
        part("Multiplexer").set(Keys.BITS, 32).set(Keys.SELECTOR_BITS, 1).pin("sel", "jump").pin("in_0", behind).pin("in_1", "target").pin("out", "pcNext").place();
        String fetched = fresh();
        Part program = part(options.contains(Option.PROGRAM_IN_EEPROM) ? "EEPROM" : "ROM").set(Keys.LABEL, "Program")
                .set(Keys.BITS, 32).set(Keys.ADDR_BITS, 8).set(Keys.DATA, new DataField(0)).pin("A", split("pc", 32, "2-9")).pin("D", fetched);
        if (options.contains(Option.PROGRAM_IN_EEPROM))
            program.pin("CS", "one").pin("WE", "zero").pin("OE", "one");
        else
            program.pin("sel", "one");
        program.place();
        String flush = has(Fault.NO_FLUSH) ? "zero" : "jump";
        String inst = multi ? register("Instruction", 32, fetched, fetch) : outerStage(fetched, 32, go, flush);
        String pc = multi && kind == Kind.MULTI_EARLY ? register("OldPC", 32, "pc", fetch) : outerStage("pc", 32, go, null);

        section("Decode: fields, control and immediate");
        String rd = split(inst, 32, "7-11");
        String funct3 = split(inst, 32, "12-14");
        String rs1 = split(inst, 32, "15-19");
        String rs2 = split(inst, 32, "20-24");
        String bit30 = split(inst, 32, "30");
        String control = fresh();
        part("ROM").set(Keys.LABEL, "Control").set(Keys.BITS, 16).set(Keys.ADDR_BITS, 5).set(Keys.DATA, control())
                .pin("A", split(inst, 32, "2-6")).pin("sel", "one").pin("D", control).place();
        if (kind != Kind.SINGLE) // an empty instruction register does nothing
            control = mux(split(inst, 32, "0"), 16, constant(16, 0), control);
        String sign = split(inst, 32, "31");
        String immI = extend(split(inst, 32, "20-31"), 12, !has(Fault.IMMEDIATE_ZERO_EXTENDED));
        String immS = extend(join(5, has(Fault.STORE_IMMEDIATE_WRONG) ? rs2 : rd, 7, split(inst, 32, "25-31")), 12, true);
        String immB = extend(join(1, "zero", 4, split(inst, 32, "8-11"), 6, split(inst, 32, "25-30"), 1, split(inst, 32, "7"), 1, sign), 13, true);
        if (has(Fault.BRANCH_OFFSET))
            immB = add(immB, constant(32, 4));
        String immU = has(Fault.LUI_SHIFTED) ? join(20, split(inst, 32, "12-31"), 12, constant(12, 0))
                : join(12, constant(12, 0), 20, split(inst, 32, "12-31"));
        String immJ = extend(join(1, "zero", 10, split(inst, 32, "21-30"), 1, split(inst, 32, "20"), 8, split(inst, 32, "12-19"), 1, sign), 21, true);
        String imm = mux(split(control, 16, "8-10"), 32, immI, immS, immB, immU, immJ, "zeros", "zeros", "zeros");

        section("Registers");
        String a;
        String b;
        registers(rs1, rs2);
        a = kind.isPipeline() ? bypass("readA", rs1) : "readA";
        b = kind.isPipeline() ? bypass("readB", rs2) : "readB";

        section("Execute");
        if (pipeline) {
            // An instruction that needs the result of the load in front of it waits one cycle.
            String wait = and("loadX", or(compare("rdX", rs1, 5, false)[1], compare("rdX", rs2, 5, false)[1]), not("jump", 1));
            part("Not").pin("in", has(Fault.NO_STALL) ? "zero" : wait).pin("out", "go").place();
            String clear = or(flush, not("go", 1));
            control = stage(control, 16, "one", clear);
            pc = stage(pc, 32, "one", null);
            imm = stage(imm, 32, "one", null);
            a = stage(a, 32, "one", null);
            b = stage(b, 32, "one", null);
            rd = stage(rd, 5, "one", null);
            funct3 = stage(funct3, 3, "one", null);
            bit30 = stage(bit30, 1, "one", null);
            String rs1X = stage(rs1, 5, "one", null);
            String rs2X = stage(rs2, 5, "one", null);
            alias(rd, 5, "rdX");
            alias(split(control, 16, "11"), 1, "loadX");
            a = forward(a, rs1X);
            b = forward(b, rs2X);
        }
        String branch = split(control, 16, "2");
        String isJal = split(control, 16, "3");
        String isJalr = split(control, 16, "4");
        String useImm = split(control, 16, "5");
        String byFunct = split(control, 16, "6");
        String isRegister = split(control, 16, "7");
        if (has(Fault.REGISTERS_SWAPPED)) {
            String swap = a;
            a = mux(isRegister, 32, a, b);
            b = mux(isRegister, 32, b, swap);
        }
        String operand = mux(useImm, 32, b, imm);
        String result = alu(a, operand, funct3, bit30, byFunct, isRegister);
        String pcBehind = add(pc, constant(32, has(Fault.JAL_LINK_IS_PC) ? 0 : 4));
        String pcTarget = add(pc, imm);
        String taken = and(branch, condition(a, b, funct3));
        if (has(Fault.BRANCH_NEVER))
            taken = "zero";
        if (has(Fault.BRANCH_ALWAYS))
            taken = branch;
        String jumps = or(taken, isJal, isJalr);
        alias(multi ? and(jumps, execute) : jumps, 1, "jump");
        String indirect = gate("And", 32, has(Fault.JALR_USES_PC) ? pcTarget : result, constant(32, 0xfffffffeL));
        part("Multiplexer").set(Keys.BITS, 32).set(Keys.SELECTOR_BITS, 1).pin("sel", isJalr).pin("in_0", pcTarget).pin("in_1", indirect).pin("out", "target").place();
        // 0: calculated, 1: load, 2: address behind a jump, 3: lui, 4: auipc
        String source = split(control, 16, "11-13");
        String value = mux(source, 32, result, result, pcBehind, imm, has(Fault.AUIPC_WITHOUT_PC) ? imm : pcTarget, "zeros", "zeros", "zeros");

        section("Memory");
        String address = stage(result, 32, "one", null);
        String data = stage(b, 32, "one", null);
        value = stage(value, 32, "one", null);
        control = stage(control, 16, "one", null);
        funct3 = stage(funct3, 3, "one", null);
        rd = stage(rd, 5, "one", null);
        alias(value, 32, "valueM");
        alias(rd, 5, "rdM");
        alias(split(control, 16, "0"), 1, "writeM");
        String store = split(control, 16, "1");
        if (has(Fault.STORE_NEVER))
            store = "zero";
        String loaded = memory(address, data, funct3, multi ? and(store, execute) : store);
        if (has(Fault.LOAD_RESULT_IS_ADDRESS))
            loaded = address;
        String back = mux(compare(split(control, 16, "11-13"), constant(3, 1), 3, false)[1], 32, value, loaded);

        section("Write back");
        back = outerStage(back, 32, "one", null);
        control = outerStage(control, 16, "one", null);
        rd = outerStage(rd, 5, "one", null);
        String write = split(control, 16, "0");
        if (has(Fault.WRITE_REGISTER_WRONG))
            rd = join(4, split(rd, 5, "0-3"), 1, "zero");
        String isZero = compare(rd, constant(5, 0), 5, false)[1];
        alias(back, 32, "back");
        alias(rd, 5, "rdW");
        boolean keepsZero = !has(Fault.X0_WRITABLE) && !options.contains(Option.X0_READS_ZERO);
        String enable = keepsZero ? and(write, not(isZero, 1)) : write;
        alias(multi ? and(enable, execute) : enable, 1, "writeW");
        return circuit;
    }

    /** Gives a net another name. */
    private void alias(String net, int bits, String name) {
        part("Driver").set(Keys.BITS, bits).pin("in", net).pin("sel", "one").pin("out", name).place();
    }

    private String bypass(String read, String number) {
        String readsZero = has(Fault.X0_WRITABLE) ? "zero" : compare(number, constant(5, 0), 5, false)[1];
        return mux(and("writeW", compare("rdW", number, 5, false)[1], not(readsZero, 1)), 32, read, "back");
    }

    private String forward(String read, String number) {
        if (has(Fault.NO_FORWARDING))
            return read;
        String fromBack = bypass(read, number);
        String isZero = compare(number, constant(5, 0), 5, false)[1];
        return mux(and("writeM", compare("rdM", number, 5, false)[1], not(isZero, 1)), 32, fromBack, "valueM");
    }

    private void registers(String rs1, String rs2) {
        String clock = options.contains(Option.REGISTERS_AT_FALLING_EDGE) ? "clkFalling" : "clk";
        String second = has(Fault.SECOND_PORT_WRONG) ? rs1 : rs2;
        String readA = fresh();
        String readB = fresh();
        if (options.contains(Option.SINGLE_REGISTERS)) {
            Part muxA = part("Multiplexer").set(Keys.BITS, 32).set(Keys.SELECTOR_BITS, 5).pin("sel", rs1).pin("out", readA);
            Part muxB = part("Multiplexer").set(Keys.BITS, 32).set(Keys.SELECTOR_BITS, 5).pin("sel", second).pin("out", readB);
            for (int i = 0; i < CpuParts.REGISTERS; i++) {
                String q = "zeros";
                if (i > 0) {
                    q = fresh();
                    register("x" + i, 32, "back", and("writeW", compare("rdW", constant(5, i), 5, false)[1]), clock, q);
                }
                muxA.pin("in_" + i, q);
                muxB.pin("in_" + i, q);
            }
            muxA.place();
            muxB.place();
        } else if (options.contains(Option.REGISTERS_IN_TWO_RAMS) || options.contains(Option.SMALL_DATA_MEMORY)) {
            String[][] ports = {{rs1, readA}, {second, readB}};
            for (String[] port : ports)
                part("RAMDualAccess").set(Keys.BITS, 32).set(Keys.ADDR_BITS, 5).pin("1A", "rdW").pin("1Din", "back").pin("str", "writeW")
                        .pin("C", clock).pin("ld", "zero").pin("1D", fresh()).pin("2A", port[0]).pin("2D", port[1]).place();
        } else
            part("RegisterFile").set(Keys.LABEL, "Registers").set(Keys.BITS, 32).set(Keys.ADDR_BITS, 5)
                    .pin("Din", "back").pin("we", "writeW").pin("Rw", "rdW").pin("C", clock).pin("Ra", rs1).pin("Rb", second)
                    .pin("Da", readA).pin("Db", readB).place();
        if (options.contains(Option.X0_READS_ZERO)) {
            readA = mux(compare(rs1, constant(5, 0), 5, false)[1], 32, readA, "zeros");
            readB = mux(compare(rs2, constant(5, 0), 5, false)[1], 32, readB, "zeros");
        }
        alias(readA, 32, "readA");
        alias(readB, 32, "readB");
    }

    private String alu(String a, String b, String funct3, String bit30, String byFunct, String isRegister) {
        String sum = add(a, b);
        String difference = has(Fault.SUB_ADDS) ? sum : arithmetic("Sub", a, b);
        String amount = has(Fault.SHIFT_AMOUNT_4_BITS) ? join(4, split(b, 32, "0-3"), 1, "zero") : split(b, 32, "0-4");
        String less = compare(a, b, 32, !has(Fault.SLT_UNSIGNED))[0];
        String below = compare(a, b, 32, has(Fault.SLTU_SIGNED))[0];
        String right = shift(a, amount, false, false);
        return mux(gateBits(funct3, byFunct), 32,
                mux(has(Fault.ADDI_SUBTRACTS) ? and(byFunct, bit30) : and(isRegister, bit30), 32, sum, difference),
                shift(a, amount, true, false),
                join(1, less, 31, constant(31, 0)),
                join(1, below, 31, constant(31, 0)),
                gate(has(Fault.XOR_IS_OR) ? "Or" : "XOr", 32, a, b),
                mux(bit30, 32, right, has(Fault.SRA_LOGICAL) ? right : shift(a, amount, false, true)),
                gate("Or", 32, a, b),
                gate("And", 32, a, b));
    }

    /** The operation 0 adds: for the address of load and store. */
    private String gateBits(String funct3, String byFunct) {
        return mux(byFunct, 3, constant(3, 0), funct3);
    }

    private String condition(String a, String b, String funct3) {
        String[] signed = compare(a, b, 32, !has(Fault.BLT_UNSIGNED));
        String[] unsigned = compare(a, b, 32, has(Fault.BLTU_SIGNED));
        String equal = signed[1];
        return mux(funct3, 1, equal, has(Fault.BNE_IS_BEQ) ? equal : not(equal, 1), "zero", "zero",
                signed[0], has(Fault.BGE_IS_GREATER) ? signed[2] : not(signed[0], 1), unsigned[0], not(unsigned[0], 1));
    }

    private String memory(String address, String data, String funct3, String store) {
        String size = split(funct3, 3, "0-1");
        String amount = join(3, constant(3, 0), 2, split(address, 32, "0-1"));
        String storeAmount = has(Fault.STORE_BYTE_WRONG_PLACE) ? constant(5, 0) : amount;
        long half = has(Fault.STORE_HALF_IS_BYTE) ? 0xffL : 0xffffL;
        long one = has(Fault.STORE_BYTE_WRITES_WORD) ? 0xffffffffL : 0xffL;
        String mask = shift(mux(size, 32, constant(32, one), constant(32, half), constant(32, 0xffffffffL), "zeros"), storeAmount, true, false);
        String moved = shift(data, storeAmount, true, false);
        String old;
        if (options.contains(Option.BYTE_RAMS)) {
            String[] bytes = new String[CpuParts.WORD_BYTES];
            for (int i = 0; i < bytes.length; i++) {
                bytes[i] = fresh();
                part("RAMDualPort").set(Keys.LABEL, "Data " + i).set(Keys.BITS, 8).set(Keys.ADDR_BITS, 8)
                        .pin("A", split(address, 32, "2-9")).pin("Din", split(moved, 32, 8 * i + "-" + (8 * i + 7))).pin("str", and(store, split(mask, 32, "" + 8 * i)))
                        .pin("C", "clk").pin("ld", "one").pin("D", bytes[i]).place();
            }
            old = join(8, bytes[0], 8, bytes[1], 8, bytes[2], 8, bytes[3]);
        } else {
            old = fresh();
            String merged = gate("Or", 32, gate("And", 32, old, not(mask, 32)), gate("And", 32, moved, mask));
            int bits = options.contains(Option.SMALL_DATA_MEMORY) ? 5 : 8;
            part("RAMDualPort").set(Keys.LABEL, "Data").set(Keys.BITS, 32).set(Keys.ADDR_BITS, bits)
                    .pin("A", split(address, 32, "2-" + (bits + 1))).pin("Din", merged).pin("str", store).pin("C", "clk").pin("ld", "one").pin("D", old).place();
        }
        String shifted = shift(old, has(Fault.LOAD_BYTE_ALWAYS_LOWEST) ? constant(5, 0) : amount, false, false);
        String low8 = split(shifted, 32, "0-7");
        String low16 = split(shifted, 32, "0-15");
        return mux(funct3, 32, extend(low8, 8, !has(Fault.LOAD_BYTE_UNSIGNED)), extend(low16, 16, !has(Fault.LOAD_HALF_UNSIGNED)),
                shifted, "zeros", extend(low8, 8, false), extend(low16, 16, false), "zeros", "zeros");
    }

    /**
     * One word for each opcode. Bit 0: write the register, 1: store, 2: branch, 3: jal, 4: jalr, 5: use the immediate,
     * 6: funct3 selects the operation, 7: two registers, 8-10: immediate I S B U J, 11-13: source of the result.
     */
    private DataField control() {
        HashMap<Integer, Integer> words = new HashMap<>();
        words.put(0x33, 1 | 1 << 6 | 1 << 7);
        words.put(0x13, 1 | 1 << 5 | 1 << 6);
        words.put(0x03, 1 | 1 << 5 | 1 << 11);
        words.put(0x23, (has(Fault.STORE_WRITES_REGISTER) ? 1 : 0) | 1 << 1 | 1 << 5 | 1 << 8);
        words.put(0x63, (has(Fault.BRANCH_WRITES_REGISTER) ? 1 : 0) | 1 << 2 | 2 << 8);
        words.put(0x6f, (has(Fault.JAL_NO_LINK) ? 0 : 1) | 1 << 3 | 4 << 8 | 2 << 11);
        words.put(0x67, 1 | 1 << 4 | 1 << 5 | 2 << 11);
        words.put(0x37, 1 | 3 << 8 | 3 << 11);
        words.put(0x17, 1 | 3 << 8 | 4 << 11);
        DataField field = new DataField(CpuParts.REGISTERS);
        for (Map.Entry<Integer, Integer> e : words.entrySet())
            field.setData(e.getKey() >> 2, e.getValue());
        return field;
    }
}
