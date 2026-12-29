/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next.cpu;

import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.library.ElementLibrary;
import de.neemann.digital.draw.shapes.ShapeFactory;
import de.neemann.digital.next.cpu.RiscvCpu.Fault;
import de.neemann.digital.next.cpu.RiscvCpu.Kind;
import de.neemann.digital.next.cpu.RiscvCpu.Option;
import junit.framework.TestCase;

import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.HashMap;

/**
 * A correct CPU must give no false alarm, and a CPU with one mistake must give the instruction with the mistake.
 */
public class CpuComparisonTest extends TestCase {
    private static final String[] PROGRAMS = {"arithmetic", "memory", "branches", "loop", "functions"};

    private static CpuTrace trace(String program) throws Exception {
        return new CpuTrace(new InputStreamReader(CpuTrace.class.getResourceAsStream("/riscv/" + program + ".trace"), StandardCharsets.UTF_8));
    }

    private static CpuComparison.Result compare(Circuit circuit, CpuTrace trace) throws Exception {
        ElementLibrary library = new ElementLibrary();
        new ShapeFactory(library);
        CpuParts parts = CpuParts.create(circuit, library);
        try {
            parts.choose(new HashMap<>());
            return new CpuComparison(parts, trace).run();
        } finally {
            parts.getModel().close();
        }
    }

    /** For example "5 sub x5, x1, x2: x5 8 2". The last two are the expected and the actual value. */
    private static String describe(CpuComparison.Result r, CpuTrace trace) {
        if (r.getKind() == CpuComparison.Kind.EQUAL)
            return "equal";
        String text = (r.getStep() + 1) + " " + trace.getSteps().get(r.getStep()).getText() + ":";
        String values = " " + Long.toHexString(r.getExpected()) + " " + Long.toHexString(r.getActual());
        switch (r.getKind()) {
            case REGISTER:
                return text + " x" + r.getPlace() + values;
            case MEMORY:
                return text + " m" + Long.toHexString(r.getPlace()) + values;
            case PC:
                return text + " pc" + values;
            default:
                return text + " stuck";
        }
    }

    private static void check(String expected, Kind kind, Fault fault, String program) throws Exception {
        CpuTrace trace = trace(program);
        assertEquals(kind + " " + fault + " " + program, expected, describe(compare(RiscvCpu.create(kind, fault), trace), trace));
    }

    public void testCorrectCpuGivesNoAlarm() throws Exception {
        for (Kind kind : Kind.values()) {
            EnumSet<Option> options = EnumSet.allOf(Option.class);
            if (!kind.isPipeline())
                options.remove(Option.REGISTERS_AT_FALLING_EDGE); // this CPU would skip the first instruction
            for (String program : PROGRAMS) {
                check(kind, program);
                for (Option o : options)
                    check(kind, program, o);
            }
        }
    }

    private static void check(Kind kind, String program, Option... options) throws Exception {
        CpuTrace trace = trace(program);
        CpuComparison.Result r = compare(RiscvCpu.create(kind, null, options), trace);
        String name = kind + " " + java.util.Arrays.toString(options) + " " + program;
        assertEquals(name, "equal", describe(r, trace));
        if (options.length == 0)
            assertEquals(name, kind.isPipeline() || kind == Kind.MULTI_EARLY, r.isPcAhead());
        if (kind == Kind.PIPELINE)
            assertTrue(name, r.isPipeline());
        assertTrue(name, r.isMemoryCompared());
    }

    /**
     * The start of a program decides if a CPU counts as a pipeline. These programs start with a jump, a store or with
     * instructions that change nothing. The last one has no end.
     */
    public void testCorrectCpuWithOtherPrograms() throws Exception {
        for (String program : new String[]{"startWithCall", "startWithClear", "startWithStore", "startWithLink", "jumpTo16", "jumpFrom16", "endless"})
            for (Kind kind : Kind.values())
                for (Option[] options : new Option[][]{{}, {Option.WORD_PC}, {Option.REGISTERS_IN_TWO_RAMS}}) {
                    CpuTrace trace = trace(program);
                    CpuComparison.Result r = compare(RiscvCpu.create(kind, null, options), trace);
                    assertEquals(kind + " " + java.util.Arrays.toString(options) + " " + program, "equal", describe(r, trace));
                }
    }

    /** The skipped instructions have no effect, so only the program counter shows the mistake. */
    public void testBranchWithoutEffect() throws Exception {
        for (Kind k : new Kind[]{Kind.SINGLE, Kind.MULTI_LATE}) {
            check("4 beq x1, x2, 0x14: pc 14 10", k, Fault.BRANCH_NEVER, "uselessBranch");
            check("6 bge x1, x2, 0x24: pc 24 18", k, Fault.BGE_IS_GREATER, "branchToOther");
        }
        CpuTrace trace = trace("uselessBranch");
        for (Kind k : new Kind[]{Kind.MULTI_EARLY, Kind.PIPELINE, Kind.SHORT_PIPELINE}) {
            CpuComparison.Result r = compare(RiscvCpu.create(k, Fault.BRANCH_NEVER), trace);
            assertEquals("equal", describe(r, trace));
            assertTrue("the panel must say that a jump can stay unseen", r.isPcAhead());
        }
    }

    /** The app must not promise that the next clock change shows a change that never comes. */
    public void testMissingChange() throws Exception {
        assertTrue(compare(RiscvCpu.create(Kind.SINGLE, Fault.STORE_NEVER), trace("memory")).isMissing());
        assertFalse(compare(RiscvCpu.create(Kind.SINGLE, Fault.SUB_ADDS), trace("arithmetic")).isMissing());
    }

    /** These mistakes give the same answer in each kind of CPU. */
    public void testFaultInEachKind() throws Exception {
        for (Kind k : Kind.values()) {
            check("5 sub x5, x1, x2: x5 8 2", k, Fault.SUB_ADDS, "arithmetic");
            check("13 slt x13, x2, x1: x13 1 0", k, Fault.SLT_UNSIGNED, "arithmetic");
            check("14 sltu x14, x2, x1: x14 0 1", k, Fault.SLTU_SIGNED, "arithmetic");
            check("9 xor x9, x2, x3: x9 fffffff1 fffffffd", k, Fault.XOR_IS_OR, "arithmetic");
            check("19 srai x19, x2, 0x1: x19 fffffffe 7ffffffe", k, Fault.SRA_LOGICAL, "arithmetic");
            check("18 srli x18, x2, 0x1c: x18 f fffff", k, Fault.SHIFT_AMOUNT_4_BITS, "arithmetic");
            check("2 addi x2, x0, -3: x2 fffffffd 3", k, Fault.ADDI_SUBTRACTS, "arithmetic");
            check("2 addi x2, x0, -3: x2 fffffffd ffd", k, Fault.IMMEDIATE_ZERO_EXTENDED, "arithmetic");
            check("25 lui x25, 0x12345: x25 12345000 12345", k, Fault.LUI_SHIFTED, "arithmetic");
            check("27 auipc x26, 0x1: x26 1068 1000", k, Fault.AUIPC_WITHOUT_PC, "arithmetic");
            check("5 sub x5, x1, x2: x5 8 fffffff8", k, Fault.REGISTERS_SWAPPED, "arithmetic");
            check("16 sltiu x16, x1, -1: x16 1 0", k, Fault.WRITE_REGISTER_WRONG, "arithmetic");
            check("5 sw x1, 4(x2): m2fc c 0", k, Fault.STORE_IMMEDIATE_WRONG, "functions");
            check("3 sw x2, 0(x1): m200 123 0", k, Fault.STORE_NEVER, "memory");
            check("14 sb x9, 0(x1): m200 17a 7a", k, Fault.STORE_BYTE_WRITES_WORD, "memory");
            check("17 sb x11, 5(x1): m204 ffff81fe ffffff81", k, Fault.STORE_BYTE_WRONG_PLACE, "memory");
            check("26 sh x17, 8(x1): m208 fffffc18 ffffff18", k, Fault.STORE_HALF_IS_BYTE, "memory");
            check("21 lb x13, 5(x1): x13 ffffff81 81", k, Fault.LOAD_BYTE_UNSIGNED, "memory");
            check("21 lb x13, 5(x1): x13 ffffff81 fffffffe", k, Fault.LOAD_BYTE_ALWAYS_LOWEST, "memory");
            check("30 lh x20, 8(x1): x20 fffffc18 fc18", k, Fault.LOAD_HALF_UNSIGNED, "memory");
            check("4 lw x3, 0(x1): x3 123 200", k, Fault.LOAD_RESULT_IS_ADDRESS, "memory");
            check("6 sw x4, 4(x1): x4 fffffffe 204", k, Fault.STORE_WRITES_REGISTER, "memory");
            check("5 beq x1, x3, 0x18: x8 0 a", k, Fault.BRANCH_WRITES_REGISTER, "branches");
            check("5 beq x1, x3, 0x18: pc 18 14", k, Fault.BRANCH_NEVER, "branches");
            check("8 bne x1, x2, 0x28: pc 28 24", k, Fault.BNE_IS_BEQ, "branches");
            check("11 blt x2, x1, 0x38: pc 38 34", k, Fault.BLT_UNSIGNED, "branches");
            check("14 bge x1, x3, 0x48: pc 48 44", k, Fault.BGE_IS_GREATER, "branches");
            check("17 bltu x1, x2, 0x58: pc 58 54", k, Fault.BLTU_SIGNED, "branches");
            check("3 jal x1, 0x24: x1 c 8", k, Fault.JAL_LINK_IS_PC, "functions");
            check("3 jal x1, 0x24: x1 c 0", k, Fault.JAL_NO_LINK, "functions");
        }
    }

    /** Without the program counter, a pipeline shows these mistakes only at a later instruction. */
    public void testFaultWithProgramCounter() throws Exception {
        for (Kind k : new Kind[]{Kind.SINGLE, Kind.MULTI_EARLY, Kind.MULTI_LATE}) {
            check("7 beq x1, x2, 0x78: pc 20 78", k, Fault.BRANCH_ALWAYS, "branches");
            check("5 beq x1, x3, 0x18: pc 18 1c", k, Fault.BRANCH_OFFSET, "branches");
            check("4 add x4, x1, x2: x4 2 a", k, Fault.SECOND_PORT_WRONG, "arithmetic");
        }
        check("33 jalr x0, 0(x1): stuck", Kind.SINGLE, Fault.JALR_USES_PC, "functions");
        check("33 jalr x0, 0(x1): pc 40 68", Kind.MULTI_EARLY, Fault.JALR_USES_PC, "functions");
        check("1 addi x1, x0, 5: stuck", Kind.SINGLE, Fault.PC_STUCK, "arithmetic");
    }

    public void testFaultOfPipeline() throws Exception {
        check("3 addi x3, x1, 7: x3 c 7", Kind.PIPELINE, Fault.NO_FORWARDING, "arithmetic");
        check("5 beq x1, x3, 0x18: pc 18 14", Kind.PIPELINE, Fault.NO_FLUSH, "branches");
        check("56 add x6, x6, x7: x6 1 200", Kind.PIPELINE, Fault.NO_STALL, "loop");
        check("11 add x3, x3, x2: x3 4 1", Kind.PIPELINE, Fault.BRANCH_OFFSET, "loop");
    }

    public void testChangedX0IsNamed() throws Exception {
        CpuTrace trace = trace("arithmetic");
        for (Kind k : Kind.values()) {
            CpuComparison.Result r = compare(RiscvCpu.create(k, Fault.X0_WRITABLE), trace);
            assertTrue(k.name(), trace.getSteps().get(r.getStep()).reads(0));
            assertEquals(k.name(), "addi x0, x1, 1", trace.getSteps().get(r.getZeroStep()).getText());
            assertEquals(k.name(), 6, r.getZeroValue());
        }
    }

    public void testOtherPlaceIsNamed() throws Exception {
        CpuComparison.Result r = compare(RiscvCpu.create(Kind.SINGLE, Fault.STORE_IMMEDIATE_WRONG), trace("functions"));
        assertEquals(0x2f8, r.getOtherPlace());
        assertEquals(0xc00, r.getOtherValue());
    }

    public void testDamagedTrace() throws Exception {
        String step = "step 00000000 00000013 | nop\n";
        for (String[] t : new String[][]{
                {"noTrace", "addi x1, x0, 5\n"},
                {"traceTooLong", "RV32I trace 1\n" + String.join("", java.util.Collections.nCopies(100001, step)) + "end limit\n"},
                {"emptyTrace", "RV32I trace 1\nend loop\n"},
                {"damagedTrace", "RV32I trace 1\nstep 00000000 00500093 x1=00000005 | addi x1, x0, 5\n"},
                {"damagedTrace", "RV32I trace 1\nstep 00000000 00500093 x99=00000005 | addi x1, x0, 5\nend loop\n"}})
            try {
                new CpuTrace(new StringReader(t[1]));
                fail(t[1]);
            } catch (CpuProblem e) {
                assertEquals(t[0], e.getCode());
            }
    }

    public void testUnexpectedRegisterBeforeLimit() throws Exception {
        CpuTrace t = new CpuTrace(new StringReader("RV32I trace 1\n"
                + "word 00000000 20002223\nword 00000004 00000013\nword 00000008 00100093\n"
                + "step 00000000 20002223 m4[00000204]=00000000 | sw x0, 516(x0)\n"
                + "step 00000004 00000013 | nop\nend limit\n"));
        assertEquals("equal", describe(compare(RiscvCpu.create(Kind.SINGLE, null), t), t));
        CpuComparison.Result result = compare(RiscvCpu.create(Kind.SINGLE, Fault.STORE_WRITES_REGISTER), t);
        assertEquals("1 sw x0, 516(x0): x4 0 204", describe(result, t));
    }

    /** Only the program counter moves, so nothing tells a pipeline from a CPU that does not jump. */
    public void testJumpWithoutAnyChange() throws Exception {
        CpuTrace t = new CpuTrace(new StringReader("RV32I trace 1\n"
                + "word 00000000 00000863\n"
                + "word 00000004 00000013\n"
                + "word 00000008 00000013\n"
                + "word 0000000c 00000013\n"
                + "word 00000010 0000006f\n"
                + "step 00000000 00000863 | beq x0, x0, 0x10\n"
                + "step 00000010 0000006f | jal x0, 0x10\n"
                + "end loop\n"));
        for (Kind k : Kind.values())
            assertEquals(k.name(), "equal", describe(compare(RiscvCpu.create(k, null), t), t));
        CpuComparison.Result unsure = compare(RiscvCpu.create(Kind.SINGLE, Fault.BRANCH_NEVER), t);
        assertEquals("equal", describe(unsure, t));
        assertTrue("the panel must say that a jump can stay unseen", unsure.isPcAhead());
        assertEquals("1 beq x0, x0, 0x10: pc 10 14", describe(compare(RiscvCpu.create(Kind.SINGLE, Fault.BRANCH_OFFSET), t), t));
    }

    /** A jump to the next instruction also throws instructions away in a pipeline. */
    public void testJumpToNextInstruction() throws Exception {
        CpuTrace t = new CpuTrace(new StringReader("RV32I trace 1\n"
                + "word 00000000 00000013\n"
                + "word 00000004 20002623\n"
                + "word 00000008 20002623\n"
                + "word 0000000c 004000ef\n"
                + "word 00000010 00111463\n"
                + "word 00000014 00000013\n"
                + "word 00000018 00000013\n"
                + "word 0000001c 00000013\n"
                + "word 00000020 008000ef\n"
                + "word 00000024 00000013\n"
                + "word 00000028 ffd00113\n"
                + "word 0000002c 20002c23\n"
                + "word 00000030 20502a23\n"
                + "word 00000034 0000006f\n"
                + "step 00000000 00000013 | nop\n"
                + "step 00000004 20002623 m4[0000020c]=00000000 | sw 0,524\n"
                + "step 00000008 20002623 m4[0000020c]=00000000 | sw 0,524\n"
                + "step 0000000c 004000ef x1=00000010 | jal 1,4\n"
                + "step 00000010 00111463 | b 1,2,1,8\n"
                + "step 00000018 00000013 | nop\n"
                + "step 0000001c 00000013 | nop\n"
                + "step 00000020 008000ef x1=00000024 | jal 1,8\n"
                + "step 00000028 ffd00113 x2=fffffffd | addi 2,0,-3\n"
                + "step 0000002c 20002c23 m4[00000218]=00000000 | sw 0,536\n"
                + "step 00000030 20502a23 m4[00000214]=00000000 | sw 5,532\n"
                + "step 00000034 0000006f | jal 0,0\n"
                + "end loop\n"));
        for (Kind k : Kind.values())
            assertEquals(k.name(), "equal", describe(compare(RiscvCpu.create(k, null), t), t));
    }
}
