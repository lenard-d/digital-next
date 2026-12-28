/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next.cpu;

/**
 * Something that prevents the comparison. The user interface has a text for each code.
 */
public final class CpuProblem extends Exception {
    private final String code;
    private final String[] args;

    /**
     * Creates a new instance
     *
     * @param code the code of the text
     * @param args the arguments of the text
     */
    public CpuProblem(String code, Object... args) {
        super(code);
        this.code = code;
        this.args = new String[args.length];
        for (int i = 0; i < args.length; i++)
            this.args[i] = String.valueOf(args[i]);
    }

    /**
     * @return the code of the text
     */
    public String getCode() {
        return code;
    }

    /**
     * @return the arguments of the text
     */
    public String[] getArgs() {
        return args;
    }
}
