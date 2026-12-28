/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */

/**
 * Compares a RISC-V CPU that is built as a circuit with the trace of a correct one.
 * <p>
 * The traces of the programs in resources/riscv come from RV Next: open the .S file there and use
 * "Export Trace for Digital Next". The format is in its file src/sidecar/PROTOCOL.md, "CPU trace".
 */
package de.neemann.digital.next.cpu;
