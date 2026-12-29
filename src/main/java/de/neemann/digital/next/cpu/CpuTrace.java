/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next.cpu;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What a correct CPU does with a program, one step for each instruction. RV Next writes this file.
 * <pre>
 * RV32I trace 1
 * word 00000000 00500093                           the program in the memory
 * step 00000000 00500093 x1=00000005 | addi x1, x0, 5
 * step 00000004 0020a423 m4[00000008]=00000007 | sw x2, 8(x1)
 * end loop
 * </pre>
 */
public final class CpuTrace {
    private static final String HEADER = "RV32I trace 1";
    private static final int HEX = 16;
    private static final long WORD_MASK = 0xffffffffL;
    /** RV Next writes at most 10000 steps. A much longer trace blocks the core. */
    private static final int MAX_STEPS = 100000;
    private static final int MAX_LINES = 4000000;

    private final TreeMap<Long, Long> words = new TreeMap<>();
    private final ArrayList<Step> steps = new ArrayList<>();
    private String end;

    /**
     * Reads a trace
     *
     * @param source the source, it is closed
     * @throws IOException IOException
     * @throws CpuProblem  if this is not a trace
     */
    public CpuTrace(Reader source) throws IOException, CpuProblem {
        try (BufferedReader r = new BufferedReader(source)) {
            if (!HEADER.equals(r.readLine()))
                throw new CpuProblem("noTrace");
            int number = 1;
            for (String line = r.readLine(); line != null && number < MAX_LINES; line = r.readLine()) {
                number++;
                try {
                    if (line.startsWith("word ")) {
                        String[] p = line.split(" ");
                        words.put(hex(p[1]), hex(p[2]));
                    } else if (line.startsWith("step "))
                        addStep(line);
                    else if (line.startsWith("end "))
                        end = line.substring("end ".length());
                } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
                    throw new CpuProblem("damagedTrace", number);
                }
            }
            if (end == null)
                throw new CpuProblem("damagedTrace", number);
            if (steps.isEmpty())
                throw new CpuProblem("emptyTrace");
        }
    }

    private void addStep(String line) throws CpuProblem {
        if (steps.size() == MAX_STEPS)
            throw new CpuProblem("traceTooLong", MAX_STEPS);
        steps.add(new Step(line));
    }

    private static long hex(String text) {
        long value = Long.parseLong(text, HEX);
        if (value < 0 || value > WORD_MASK)
            throw new NumberFormatException(text);
        return value;
    }

    /**
     * @return the memory before the program starts: byte address to word
     */
    public Map<Long, Long> getWords() {
        return words;
    }

    /**
     * @return the instructions in the order of their execution
     */
    public List<Step> getSteps() {
        return steps;
    }

    /**
     * @param word an instruction
     * @return the bits that hold the target register in most instructions
     */
    static int target(long word) {
        return (int) (word >> 7) & 31;
    }

    /**
     * @param word an instruction
     * @return true if it is sb, sh or sw
     */
    static boolean isStore(long word) {
        return (word & 0x7f) == 0x23;
    }

    /**
     * @return true if the last instruction jumps to itself, so that a CPU waits there
     */
    public boolean endsInLoop() {
        return end.equals("loop");
    }

    /**
     * One executed instruction
     */
    public static final class Step {
        private final long address;
        private final long word;
        private final String text;
        private int register = -1;
        private long value;
        private int storeSize;
        private long storeAddress;
        private long storeValue;

        private Step(String line) {
            int bar = line.indexOf(" | ");
            text = line.substring(bar + 3);
            String[] p = line.substring(0, bar).split(" ");
            address = hex(p[1]);
            word = hex(p[2]);
            for (int i = 3; i < p.length; i++) {
                int eq = p[i].indexOf('=');
                long v = hex(p[i].substring(eq + 1));
                if (p[i].charAt(0) == 'x') {
                    register = Integer.parseInt(p[i].substring(1, eq));
                    if (register < 1 || register >= CpuParts.REGISTERS)
                        throw new NumberFormatException(p[i]);
                    value = v;
                } else {
                    storeSize = Integer.parseInt(p[i].substring(1, 2));
                    if (storeSize != 1 && storeSize != 2 && storeSize != 4)
                        throw new NumberFormatException(p[i]);
                    storeAddress = hex(p[i].substring(3, eq - 1));
                    storeValue = v;
                }
            }
        }

        /**
         * @return the address of the instruction
         */
        public long getAddress() {
            return address;
        }

        /**
         * @return the instruction as the assembler writes it
         */
        public String getText() {
            return text;
        }

        /**
         * @return the number of the written register, -1 if there is none
         */
        public int getRegister() {
            return register;
        }

        /**
         * @return the value of the written register
         */
        public long getValue() {
            return value;
        }

        /**
         * @return the number of stored bytes, 0 if the instruction stores nothing
         */
        public int getStoreSize() {
            return storeSize;
        }

        /**
         * @return the address of the stored bytes
         */
        public long getStoreAddress() {
            return storeAddress;
        }

        /**
         * @return the stored value
         */
        public long getStoreValue() {
            return storeValue;
        }

        /**
         * @return true for beq, bne, blt, bge, bltu and bgeu
         */
        boolean isBranch() {
            return (word & 0x7f) == 0x63;
        }

        /**
         * @return true for jal and jalr
         */
        boolean isJump() {
            return (word & 0x7f) == 0x6f || (word & 0x7f) == 0x67;
        }

        /**
         * @return where a branch goes when its condition is true
         */
        long getBranchTarget() {
            long offset = (word >> 7 & 0x1e) | (word >> 20 & 0x7e0) | (word << 4 & 0x800) | ((word >> 31) * -0x1000L);
            return address + offset & WORD_MASK;
        }

        /**
         * @param number the number of a register
         * @return true if the instruction reads this register
         */
        boolean reads(int number) {
            int opcode = (int) (word & 0x7f);
            boolean first = opcode == 0x33 || opcode == 0x13 || opcode == 0x03 || opcode == 0x23 || opcode == 0x63 || opcode == 0x67;
            boolean second = opcode == 0x33 || opcode == 0x23 || opcode == 0x63;
            return first && (word >> 15 & 0x1f) == number || second && (word >> 20 & 0x1f) == number;
        }

        /**
         * @return the number in the field for the destination register, also if the instruction has none
         */
        int getDestinationField() {
            return target(word);
        }
    }
}
