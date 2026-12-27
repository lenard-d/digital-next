/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.PinException;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.integration.FileScanner;
import de.neemann.digital.integration.Resources;
import junit.framework.TestCase;

import java.io.File;
import java.util.List;
import java.util.Random;

/** Verify the result after Digital has normalized the wires and replayed the edit. */
public class TidyLayoutTest extends TestCase {
    private static final ItemSelection ALL = new ItemSelection(new int[0], new int[0]);
    private int changed;

    public void testExamples() throws Exception {
        File root = new File(Resources.getRoot().getParentFile().getParentFile(), "main/dig");
        int checked = new FileScanner(file -> {
            DocumentSession doc = new DocumentSession(1, file);
            try {
                TidyLayout plan = TidyLayout.plan(doc.getCircuit(), ALL, "tidy");
                if (plan != null) {
                    verifyEdit(doc, plan);
                    changed++;
                }
            } catch (PinException unsafe) {
                assertFalse(doc.getUndo().undoAvailable());
            }
        }).noOutput().scan(root);
        assertTrue(checked >= 330);
        System.out.println("Tidy changed " + changed + " of " + checked + " examples");
    }

    private void verifyEdit(DocumentSession doc, TidyLayout plan) throws Exception {
        List<Integer> groups = TidyLayout.connections(doc.getCircuit());
        doc.modify(plan);
        assertEquals(groups, TidyLayout.connections(doc.getCircuit()));
        doc.undo();
        assertFalse(doc.getUndo().undoAvailable());
        doc.redo();
        assertEquals(groups, TidyLayout.connections(doc.getCircuit()));
    }

    public void testRandomIndependentSignals() throws Exception {
        Random random = new Random(31);
        for (int trial = 0; trial < 100; trial++) {
            DocumentSession doc = new DocumentSession(1, (File) null);
            Circuit circuit = doc.getCircuit();
            int rows = 2 + random.nextInt(8);
            for (int i = 0; i < rows; i++) {
                Vector from = new Vector(0, i * 120);
                Vector to = new Vector(200, i * 120 + (random.nextBoolean() ? 20 : -20));
                circuit.add(doc.createElement("In", null).setPos(from));
                circuit.add(doc.createElement("Out", null).setPos(to));
                circuit.add(new Wire(from, to));
            }
            TidyLayout plan = TidyLayout.plan(circuit, ALL, "tidy");
            assertNotNull(plan);
            plan.modify(circuit);
            assertEquals(rows, circuit.getWires().size());
            for (int i = 0; i < rows; i++) {
                Wire w = circuit.getWires().get(i);
                assertEquals(w.p1.y, w.p2.y);
                assertEquals(200, Math.abs(w.p1.x - w.p2.x));
            }
            List<Integer> groups = TidyLayout.connections(circuit);
            for (int i = 0; i < rows; i++) {
                assertEquals(2 * i, groups.get(2 * i).intValue());
                assertEquals(2 * i, groups.get(2 * i + 1).intValue());
            }
            assertNull(TidyLayout.plan(circuit, ALL, "tidy"));
        }
    }

    public void testRefuseWireThroughUnselectedPin() throws Exception {
        DocumentSession doc = new DocumentSession(1, (File) null);
        Circuit c = doc.getCircuit();
        VisualElement obstacle = doc.createElement("Out", null).setPos(new Vector(100, 0));
        c.add(obstacle);
        c.add(new Wire(new Vector(0, 0), new Vector(200, 80)));
        try {
            TidyLayout.plan(c, new ItemSelection(new int[0], new int[]{0}), "tidy");
            fail("wire would run through the output");
        } catch (PinException expected) {
            assertEquals(1, c.getWires().size());
            assertEquals(80, c.getWires().get(0).p2.y);
        }
    }
}
