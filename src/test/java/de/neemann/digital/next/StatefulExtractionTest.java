/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.Model;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.Signal;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.library.ElementLibrary;
import de.neemann.digital.draw.model.ModelCreator;
import de.neemann.digital.draw.model.ModelEntry;
import de.neemann.digital.draw.shapes.ShapeFactory;
import junit.framework.TestCase;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** Compare the saved hierarchy with the original circuit after every clock transition. */
public class StatefulExtractionTest extends TestCase {
    public void testProcessor() throws Exception {
        compare(copy("src/main/dig/processor", "Processor.dig"), 1);
    }

    public void testInstructionFromROM() throws Exception {
        // The output of a ROM is a tri-state output. Reading it is safe.
        compare(copy("src/main/dig/processor", "Processor.dig"), 10);
        compare(copy("src/main/dig/processor", "Processor.dig"), 0, 1, 2, 3, 4, 5, 6, 7, 9, 10, 17);
    }

    public void testLibraryCPU() throws Exception {
        compare(copy("src/main/dig/74xx", "CrazySmallCPU.dig"), 4, 5);
    }

    public void testGenericInstances() throws Exception {
        compare(copy("src/main/dig/generic/gray", "TestGray.dig"), 9, 10);
    }

    public void testFlipFlops() throws Exception {
        File counter = copy("src/main/dig/test", "CounterWithTest.dig");
        compare(counter, 1, 2, 3, 4, 5, 6);
        File block = new File(counter.getParentFile(), "ControlBlock.dig");
        Circuit child = new DocumentSession(4, block).getCircuit();
        assertEquals("Q_1", child.getOutputNames().get(0).getName());
        assertEquals("Q_0", child.getOutputNames().get(1).getName());
    }

    public void testBlockRAM() throws Exception {
        compare(copy("src/test/resources/dig/test/vhdl/ram", "blockRAM.dig"), 9, 10, 11, 12);
    }

    public void testRelativePath() throws Exception {
        File file = copy("src/main/dig/processor", "Processor.dig");
        Files.write(file.toPath(), new String(Files.readAllBytes(file.toPath()), "UTF-8")
                .replace("Register.dig", "core/Register.dig").getBytes("UTF-8"));
        compare(file, 1);
    }

    public void testFixedRolesStayInParent() throws Exception {
        DocumentSession doc = new DocumentSession(1, copy("src/main/dig/processor", "Processor.dig"));
        refused(doc, 59, "extractProgram");
        refused(doc, 13, "extractCounter:PC.dig");
        refused(doc, 8, "extractBus:" + doc.getLibrary().getElementType("Driver").getTranslatedName());
        refused(doc, 16, "extractRam");
        doc.getCircuit().getElements().get(1).getElementAttributes().set(Keys.VALUE_IS_PROBE, true);
        refused(doc, 1, "extractProbe:Register.dig");
    }

    private void refused(DocumentSession doc, int index, String reason) throws Exception {
        try {
            new ExtractSubcircuit(doc, new ItemSelection(new int[]{index}, new int[0])).create("Unsafe", "Extract");
            fail("Accepted " + index);
        } catch (IOException ex) {
            assertTrue(ex.getMessage(), ex.getMessage().startsWith(reason));
        }
        assertFalse(new File(doc.getFile().getParentFile(), "Unsafe.dig").exists());
    }

    public void testIndependentClocksAndEnable() throws Exception {
        Random random = new Random(473);
        ShapeFactory shapes = new ShapeFactory(new ElementLibrary());
        for (int i = 0; i < 12; i++) {
            Circuit circuit = new Circuit();
            addStorage(circuit, shapes, "Register", 100, 1 + random.nextInt(32));
            addStorage(circuit, shapes, i % 2 == 0 ? "D_FF_AS" : "D_FF", 400, 1);
            File file = Files.createTempDirectory("extract").resolve("Storage.dig").toFile();
            circuit.save(file);
            compare(file, 0, 5);
        }
    }

    private void addStorage(Circuit circuit, ShapeFactory shapes, String name, int y, int width) throws Exception {
        VisualElement part = new VisualElement(name).setShapeFactory(shapes).setPos(new Vector(200, y));
        part.getElementAttributes().setBits(width);
        circuit.add(part);
        for (Pin pin : part.getPins()) {
            boolean input = pin.getDirection() == Pin.Direction.input;
            String type = input ? ("C".equals(pin.getName()) ? "Clock" : "In") : "Out";
            VisualElement io = new VisualElement(type).setShapeFactory(shapes)
                    .setPos(pin.getPos().add(input ? -120 : 120, 0));
            io.getElementAttributes().set(Keys.LABEL, "P" + circuit.getElements().size())
                    .setBits(!input || "D".equals(pin.getName()) ? width : 1);
            circuit.add(io);
            circuit.getWires().add(new Wire(io.getPos(), pin.getPos()));
        }
    }

    private File copy(String folder, String name) throws Exception {
        Path source = new File(folder).toPath();
        Path target = Files.createTempDirectory("extract");
        try (Stream<Path> paths = Files.walk(source)) {
            for (Path path : (Iterable<Path>) paths::iterator)
                if (!source.equals(path))
                    Files.copy(path, target.resolve(source.relativize(path)));
        }
        return target.resolve(name).toFile();
    }

    private void compare(File file, int... selection) throws Exception {
        DocumentSession doc = new DocumentSession(1, file);
        ExtractSubcircuit plan = new ExtractSubcircuit(doc, new ItemSelection(selection, new int[0]));
        plan.create("ControlBlock", "Extract");
        File saved = new File(file.getParentFile(), "Changed.dig");
        doc.save(saved);
        doc.undo();
        assertTrue(plan.file().isFile());
        DocumentSession original = new DocumentSession(2, file);
        DocumentSession changed = new DocumentSession(3, saved);
        assertEquals(original.getCircuit().getElements().size(), doc.getCircuit().getElements().size());
        assertEquals(original.getCircuit().getWires().size(), doc.getCircuit().getWires().size());
        ModelCreator source = new ModelCreator(original.getCircuit(), original.getLibrary());
        ModelCreator result = new ModelCreator(changed.getCircuit(), changed.getLibrary());
        Model before = source.createModel(false);
        Model after = result.createModel(false);
        try {
            List<VisualElement> moved = new ItemSelection(selection, new int[0]).getElements(original.getCircuit());
            List<ObservableValue> expected = outputs(source, part -> moved.contains(part)
                    && !part.getElementName().equals("Out") && !part.getElementName().equals("Clock"));
            List<ObservableValue> actual = outputs(result, part -> part.getElementName().equals("ControlBlock.dig"));
            assertFalse(expected.isEmpty());
            assertEquals(expected.size(), actual.size());
            assertEquals(before.getClocks().size(), after.getClocks().size());
            assertFalse(before.getClocks().isEmpty());
            before.init(false);
            after.init(false);
            assertFalse(before.getSignals().isEmpty());
            assertEquals(before.getInputs().size(), after.getInputs().size());
            if (file.getName().equals("Storage.dig"))
                assertEquals(2, before.getClocks().size());
            Random random = new Random(283);
            for (int step = 0; step < 512; step++) {
                for (int i = 0; i < before.getInputs().size(); i++) {
                    long value = random.nextLong();
                    before.getInputs().get(i).getValue().setValue(value);
                    after.getInputs().get(i).getValue().setValue(value);
                }
                for (int i = 0; i < before.getClocks().size(); i++) {
                    int level = (step >> i) & 1;
                    before.getClocks().get(i).getClockOutput().setValue(level);
                    after.getClocks().get(i).getClockOutput().setValue(level);
                }
                before.doStep(false);
                after.doStep(false);
                assertEquals("step " + step, signals(before), signals(after));
                for (int i = 0; i < expected.size(); i++) {
                    assertEquals(expected.get(i).getHighZ(), actual.get(i).getHighZ());
                    assertEquals(expected.get(i).getValueHighZIsZero(), actual.get(i).getValueHighZIsZero());
                }
            }
        } finally {
            before.close();
            after.close();
        }
    }

    // Digital flattens nested blocks in file order. Compare even the unlabelled internal outputs.
    private List<ObservableValue> outputs(ModelCreator model, Predicate<VisualElement> moved) {
        List<ObservableValue> outputs = new ArrayList<>();
        for (ModelEntry entry : model)
            if (moved.test(entry.getContainingVisualElement()))
                for (int i = 0; i < entry.getIoState().outputCount(); i++)
                    outputs.add(entry.getIoState().getOutput(i));
        return outputs;
    }

    private Map<String, String> signals(Model model) {
        Map<String, String> values = new TreeMap<>();
        for (Signal signal : model.getSignals()) {
            ObservableValue value = signal.getValue();
            values.put(signal.getName(), value.getHighZ() + "/" + value.getValueHighZIsZero());
        }
        return values;
    }
}
