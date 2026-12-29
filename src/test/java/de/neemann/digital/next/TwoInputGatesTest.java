/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.analyse.ModelAnalyser;
import de.neemann.digital.analyse.TruthTable;
import de.neemann.digital.core.Model;
import de.neemann.digital.core.Signal;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.library.ElementLibrary;
import de.neemann.digital.draw.model.ModelCreator;
import de.neemann.digital.draw.shapes.ShapeFactory;
import junit.framework.TestCase;

import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * A circuit with one kind of gate and at most two inputs per gate has the truth table
 * it was created from, and contains no other gates. Negations are gates with connected inputs.
 */
public class TwoInputGatesTest extends TestCase {
    private static final Set<String> NO_GATES = Set.of("In", "Out", "Const");
    private final ElementLibrary library = new ElementLibrary();
    private final ShapeFactory shapeFactory = new ShapeFactory(library);

    /** All 256 functions of three inputs. */
    public void testAllFunctionsOfThreeInputs() throws Exception {
        for (int f = 0; f < 256; f++) {
            TruthTable tt = table(3, 1);
            for (int row = 0; row < 8; row++)
                tt.setValue(row, 3, (f >> row) & 1);
            check(tt, "function " + f);
        }
    }

    /** Random functions with don't cares and two outputs, of four and five inputs. */
    public void testRandomFunctionsOfFourAndFiveInputs() throws Exception {
        Random random = new Random(42);
        for (int inputs = 4; inputs <= 5; inputs++)
            for (int n = 0; n < 100; n++) {
                TruthTable tt = table(inputs, 2);
                for (int row = 0; row < tt.getRows(); row++)
                    for (int out = 0; out < 2; out++)
                        tt.setValue(row, inputs + out, random.nextInt(n % 2 == 0 ? 2 : 3));
                check(tt, inputs + " inputs, table " + n);
            }
    }

    /** A function that is one input needs no gate, its negation one gate, a constant no gate and no input. */
    public void testSimplestFunctions() throws Exception {
        assertEquals(0, gates(0b11110000, "nandTwo"));
        assertEquals(1, gates(0b00001111, "nandTwo"));
        assertEquals(1, gates(0b00001111, "norTwo"));
        assertEquals(0, gates(0b11111111, "nandTwo"));
        assertEquals(0, gates(0b00000000, "norTwo"));
    }

    private int gates(int function, String mode) throws Exception {
        TruthTable tt = table(3, 1);
        for (int row = 0; row < 8; row++)
            tt.setValue(row, 3, (function >> row) & 1);
        int gates = 0;
        for (VisualElement ve : Features.synthesize(tt, shapeFactory, mode).getElements())
            if (!NO_GATES.contains(ve.getElementName()))
                gates++;
        return gates;
    }

    /** The buttons without an input limit do not create Not gates either. */
    public void testNoNotGatesWithoutInputLimit() throws Exception {
        for (int f = 0; f < 256; f++) {
            TruthTable tt = table(3, 1);
            for (int row = 0; row < 8; row++)
                tt.setValue(row, 3, (f >> row) & 1);
            check(tt, "nand", "NAnd", "function " + f);
            check(tt, "nor", "NOr", "function " + f);
        }
    }

    private static TruthTable table(int inputs, int outputs) {
        TruthTable tt = new TruthTable();
        for (int i = 0; i < inputs; i++)
            tt.addVariable();
        for (int i = 0; i < outputs; i++)
            tt.addResult();
        return tt;
    }

    private void check(TruthTable tt, String name) throws Exception {
        check(tt, "nandTwo", "NAnd", name);
        check(tt, "norTwo", "NOr", name);
    }

    private void check(TruthTable expected, String mode, String gate, String name) throws Exception {
        String message = mode + ", " + name;
        Circuit circuit = Features.synthesize(expected, shapeFactory, mode);
        for (VisualElement ve : circuit.getElements()) {
            if (ve.getElementName().equals(gate) && mode.endsWith("Two"))
                assertEquals(message, 2, (int) ve.getElementAttributes().get(Keys.INPUT_COUNT));
            assertTrue(message + ": " + ve.getElementName(), ve.getElementName().equals(gate) || NO_GATES.contains(ve.getElementName()));
        }

        Model model = new ModelCreator(circuit, library).createModel(false);
        try {
            if (model.getInputs().isEmpty())
                checkConstant(expected, model, message);
            else
                checkTable(expected, new ModelAnalyser(model).analyse(), message);
        } finally {
            model.close();
        }
    }

    /** The builder leaves out inputs that no output needs, so the columns are found by name. */
    private static void checkTable(TruthTable expected, TruthTable actual, String message) {
        List<String> inputs = expected.getVarNames();
        for (int row = 0; row < expected.getRows(); row++) {
            int actualRow = 0;
            for (String v : actual.getVarNames())
                actualRow = actualRow * 2 + expected.getValue(row, inputs.indexOf(v));
            for (String out : expected.getResultNames()) {
                int e = expected.getValue(row, inputs.size() + expected.getResultNames().indexOf(out));
                int a = actual.getValue(actualRow, actual.getVarNames().size() + actual.getResultNames().indexOf(out));
                if (e < 2)
                    assertEquals(message + ", row " + row + ", " + out, e, a);
            }
        }
    }

    /** A circuit without inputs cannot be analysed as a table; its outputs are constant. */
    private static void checkConstant(TruthTable expected, Model model, String message) throws Exception {
        model.init();
        for (Signal out : model.getOutputs())
            for (int row = 0; row < expected.getRows(); row++) {
                int e = expected.getValue(row, expected.getVarNames().size() + expected.getResultNames().indexOf(out.getName()));
                if (e < 2)
                    assertEquals(message + ", " + out.getName(), e, out.getValue().getValue());
            }
    }
}
