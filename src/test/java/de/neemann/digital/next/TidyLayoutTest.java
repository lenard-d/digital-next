/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.basic.And;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.io.In;
import de.neemann.digital.core.io.Out;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.shapes.CustomCircuitShapeType;
import de.neemann.digital.integration.FileScanner;
import de.neemann.digital.integration.Resources;
import junit.framework.TestCase;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

/** Checks the result after Digital has joined the wires and has applied the edit. */
public class TidyLayoutTest extends TestCase {
    private static final ItemSelection ALL = new ItemSelection(new int[0], new int[0]);
    private static final File EXAMPLES = new File(Resources.getRoot().getParentFile().getParentFile(), "main/dig");

    /** The examples are drawn with care. Tidy must keep every connection and must not make one of them worse. */
    public void testExamples() throws Exception {
        List<File> files = new ArrayList<>();
        new FileScanner(files::add).noOutput().scan(EXAMPLES);
        assertTrue(files.size() >= 330);
        long changed = files.parallelStream().filter(TidyLayoutTest::isChanged).count();
        assertTrue(changed > 0);
    }

    private static boolean isChanged(File file) {
        try {
            DocumentSession doc = new DocumentSession(1, file);
            Circuit before = doc.getCircuit().createDeepCopy();
            try {
                tidy(doc, ALL);
            } catch (TidyLayout.Refused refused) {
                assertFalse(file.getName(), doc.getUndo().undoAvailable());
                return false;
            }
            assertTrue(file.getName(), slanted(doc.getCircuit()) <= slanted(before));
            // Parts that cover each other move apart, and a wire over a part goes around it. That can be a little longer.
            if (slanted(before) == 0)
                assertTrue(file.getName(), length(doc.getCircuit()) <= length(before) * 1.2);
            assertRefused(TidyLayout.Reason.UNCHANGED, doc.getCircuit());
            return true;
        } catch (Exception e) {
            throw new AssertionError(file.getName(), e);
        }
    }

    /** Moves all parts a little, as a user does while building, and expects right angles everywhere. */
    public void testMessyCircuits() throws Exception {
        for (String name : new String[]{"combinatorial/FullAdder.dig", "sequential/Counter-JK.dig", "sequential/JK-MS.dig",
                "processor/Processor.dig"}) {
            Circuit circuit = new DocumentSession(1, new File(EXAMPLES, name)).getCircuit();
            circuit.getAttributes().set(Keys.LOCKED_MODE, false);
            push(circuit, new Random(7));
            assertTrue(name, slanted(circuit) > 0);
            Circuit same = circuit.createDeepCopy();
            tidy(circuit, ALL);
            tidy(same, ALL);
            assertEquals(name, 0, slanted(circuit));
            assertEquals("the same input gives the same output", drawing(circuit), drawing(same));
        }
    }

    public void testUndoIsOneStep() throws Exception {
        DocumentSession doc = new DocumentSession(1, (File) null);
        gate(doc);
        String before = drawing(doc.getCircuit());
        tidy(doc, ALL);
        String after = drawing(doc.getCircuit());
        assertFalse(before.equals(after));
        doc.undo();
        assertEquals(before, drawing(doc.getCircuit()));
        doc.redo();
        assertEquals(after, drawing(doc.getCircuit()));
    }

    public void testGateMovesToItsInputs() throws Exception {
        DocumentSession doc = new DocumentSession(1, (File) null);
        gate(doc);
        tidy(doc, ALL);
        assertEquals(0, slanted(doc.getCircuit()));
        assertEquals("three straight wires", 3, doc.getCircuit().getWires().size());
    }

    public void testOnlyTheSelectionMoves() throws Exception {
        DocumentSession doc = new DocumentSession(1, (File) null);
        gate(doc);
        int second = doc.getCircuit().getElements().size();
        gate(doc, new Vector(0, 400));
        Circuit circuit = doc.getCircuit();
        List<Vector> places = places(circuit);
        List<Wire> others = new ArrayList<>();
        for (Wire w : circuit.getWires())
            if (w.p1.y < 300)
                others.add(new Wire(w));

        tidy(doc, new ItemSelection(IntStream.range(second, 2 * second).toArray(), new int[0]));

        circuit = doc.getCircuit();
        assertEquals(places.subList(0, second), places(circuit).subList(0, second));
        assertFalse(places.equals(places(circuit)));
        for (Wire w : others)
            assertTrue(w.isIncludedIn(circuit.getWires()));
        assertEquals(others.size(), slanted(circuit));
    }

    /** A parent circuit can draw this one with its pins where the inputs and outputs are here. */
    public void testPinsStayForTheLayoutShape() throws Exception {
        DocumentSession doc = new DocumentSession(1, (File) null);
        gate(doc);
        Circuit circuit = doc.getCircuit();
        circuit.getAttributes().set(Keys.SHAPE_TYPE, CustomCircuitShapeType.LAYOUT);
        List<Vector> places = places(circuit);
        tidy(doc, ALL);
        circuit = doc.getCircuit();
        List<Vector> now = places(circuit);
        for (int i = 0; i < places.size(); i++)
            if (!circuit.getElements().get(i).equalsDescription(And.DESCRIPTION))
                assertEquals(places.get(i), now.get(i));
        assertEquals(0, slanted(circuit));
    }

    public void testRefusals() throws Exception {
        Circuit circuit = new Circuit();
        assertRefused(TidyLayout.Reason.UNCHANGED, circuit);

        DocumentSession far = new DocumentSession(1, (File) null);
        far.getCircuit().add(far.createElement("In", null).setPos(new Vector(0, 0)));
        far.getCircuit().add(far.createElement("Out", null).setPos(new Vector(2_000_000, 2_000_000)));
        assertRefused(TidyLayout.Reason.TOO_LARGE, far.getCircuit());

        DocumentSession missing = new DocumentSession(1, (File) null);
        gate(missing);
        missing.getCircuit().add(missing.createElement("noSuchFile.dig", null).setPos(new Vector(0, 600)));
        assertRefused(TidyLayout.Reason.MISSING_PART, missing.getCircuit());

        DocumentSession locked = new DocumentSession(1, (File) null);
        gate(locked);
        locked.getCircuit().getAttributes().set(Keys.LOCKED_MODE, true);
        assertRefused(TidyLayout.Reason.LOCKED, locked.getCircuit());
    }

    /** Two inputs, a gate and an output. No pin is in line with the pin on the other end of its wire. */
    private static void gate(DocumentSession doc) {
        gate(doc, new Vector(0, 0));
    }

    private static void gate(DocumentSession doc, Vector at) {
        Circuit circuit = doc.getCircuit();
        VisualElement and = doc.createElement(And.DESCRIPTION.getName(), null).setPos(at.add(200, 60));
        VisualElement a = doc.createElement(In.DESCRIPTION.getName(), null).setPos(at);
        VisualElement b = doc.createElement(In.DESCRIPTION.getName(), null).setPos(at.add(0, 60));
        VisualElement y = doc.createElement(Out.DESCRIPTION.getName(), null).setPos(at.add(400, 0));
        for (VisualElement part : new VisualElement[]{and, a, b, y})
            circuit.add(part);
        circuit.add(new Wire(a.getPos(), and.getPins().get(0).getPos()));
        circuit.add(new Wire(b.getPos(), and.getPins().get(1).getPos()));
        circuit.add(new Wire(and.getPins().get(2).getPos(), y.getPos()));
    }

    /** Moves each part by up to two steps. The wire ends at its pins go with it. */
    private static void push(Circuit circuit, Random random) throws Exception {
        List<Integer> connections = TidyLayout.connections(circuit);
        for (int i = 0; i < circuit.getElements().size(); i++) {
            Vector step = new Vector(20 * (random.nextInt(5) - 2), 20 * (random.nextInt(5) - 2));
            Circuit copy = circuit.createDeepCopy();
            VisualElement part = copy.getElements().get(i);
            for (Wire w : copy.getWires())
                part.getPins().forEach(pin -> {
                    if (w.p1.equals(pin.getPos()))
                        w.p1 = w.p1.add(step);
                    else if (w.p2.equals(pin.getPos()))
                        w.p2 = w.p2.add(step);
                });
            part.move(step);
            copy.elementsMoved();
            if (connections.equals(TidyLayout.connections(copy))) {
                circuit.getElements().get(i).move(step);
                circuit.getWires().clear();
                circuit.getWires().addAll(copy.getWires());
                circuit.elementsMoved();
            }
        }
    }

    private static void tidy(DocumentSession doc, ItemSelection selection) throws Exception {
        List<Integer> connections = TidyLayout.connections(doc.getCircuit());
        doc.modify(TidyLayout.plan(doc.getCircuit(), selection, "tidy"));
        assertEquals(connections, TidyLayout.connections(doc.getCircuit()));
    }

    private static void tidy(Circuit circuit, ItemSelection selection) throws Exception {
        List<Integer> connections = TidyLayout.connections(circuit);
        TidyLayout.plan(circuit, selection, "tidy").modify(circuit);
        assertEquals(connections, TidyLayout.connections(circuit));
    }

    private static void assertRefused(TidyLayout.Reason reason, Circuit circuit) {
        try {
            TidyLayout.plan(circuit, ALL, "tidy");
            fail("expected " + reason);
        } catch (TidyLayout.Refused refused) {
            assertEquals(reason, refused.reason());
        }
    }

    private static int slanted(Circuit circuit) {
        return (int) circuit.getWires().stream().filter(w -> w.p1.x != w.p2.x && w.p1.y != w.p2.y).count();
    }

    private static int length(Circuit circuit) {
        return circuit.getWires().stream().mapToInt(w -> Math.abs(w.p1.x - w.p2.x) + Math.abs(w.p1.y - w.p2.y)).sum();
    }

    private static List<Vector> places(Circuit circuit) {
        List<Vector> places = new ArrayList<>();
        for (VisualElement part : circuit.getElements())
            places.add(part.getPos());
        return places;
    }

    private static String drawing(Circuit circuit) {
        return places(circuit) + " " + circuit.getWires();
    }
}
