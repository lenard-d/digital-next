/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.ElementTypeDescription;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.library.ElementLibrary;
import de.neemann.digital.draw.library.ElementNotFoundException;
import de.neemann.digital.draw.model.ModelCreator;
import de.neemann.digital.draw.model.ModelEntry;
import de.neemann.digital.draw.model.Net;
import de.neemann.digital.draw.model.NetList;
import de.neemann.digital.draw.shapes.ShapeFactory;
import de.neemann.digital.undo.Modification;
import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Plan both circuits on copies. Only the final parent replacement belongs to undo. */
final class ExtractSubcircuit {
    private static final List<String> LOGIC = Arrays.asList("And", "NAnd", "Or", "NOr", "XOr", "XNOr",
            "Not", "Splitter", "Multiplexer", "Demultiplexer", "Const", "Ground", "VDD");
    private static final Comparator<Vector> ORDER = Comparator.comparingInt((Vector v) -> v.y).thenComparingInt(v -> v.x);
    private final DocumentSession doc;
    private final Circuit outer;
    private final Circuit inner = new Circuit();
    private final Map<Pin, VisualElement> owners = new IdentityHashMap<>();
    private final List<Port> ports = new ArrayList<>();
    private final SubcircuitWiring outside;
    private final SubcircuitWiring inside = new SubcircuitWiring(inner);
    private final Set<VisualElement> selected;

    ExtractSubcircuit(DocumentSession doc, ItemSelection selection) throws Exception {
        this.doc = doc;
        if (doc.getFile() == null || !doc.getFile().isFile())
            throw new IOException("Save the circuit before creating a subcircuit.");
        outer = doc.getCircuit().createDeepCopy();
        outside = new SubcircuitWiring(outer);
        selected = new HashSet<>(selection.getElements(outer));
        if (selected.isEmpty())
            throw new IOException("Select gates or splitters. Wires alone cannot form a subcircuit.");
        checkParts();
        NetList nets = new NetList(outer);
        ModelCreator model = new ModelCreator(outer, doc.getLibrary(), false, nets, "", 0, null);
        for (ModelEntry entry : model)
            for (Pin pin : entry.getPins()) {
                owners.put(pin, entry.getVisualElement());
                if (nets.getNetOfPin(pin) == null)
                    (selected.contains(entry.getVisualElement()) ? inside : outside).unused(pin.getPos());
            }
        Set<Wire> wires = new HashSet<>(selection.getWires(outer));
        for (Net net : nets)
            partition(net, wires);
        if (ports.isEmpty())
            throw new IOException("The selection has no connections to other parts.");
        model.createModel(false);
        for (VisualElement part : selection.getElements(outer))
            inner.add(part);
        outer.getElements().removeAll(selected);
    }

    private void checkParts() throws IOException {
        if (outer.getAttributes().get(Keys.LOCKED_MODE))
            throw new IOException("Unlock this circuit before extracting parts.");
        if (outer.getAttributes().get(Keys.IS_GENERIC))
            throw new IOException("Generic circuits cannot be split.");
        for (VisualElement part : outer.getElements()) {
            String name = part.getElementName();
            if (part.getElementAttributes().get(Keys.IS_HIGH_Z) || part.getElementAttributes().get(Keys.INPUT_DEFAULT).isHighZ())
                throw new IOException("Tri-state signals cannot be split.");
            if (!LOGIC.contains(name)) {
                if (!Arrays.asList("In", "Out", "Testcase", "Text").contains(name))
                    throw new IOException("Unsupported part: " + name + ". Use gates, splitters and ordinary inputs and outputs.");
                if (selected.contains(part))
                    throw new IOException("Leave " + name + " outside the selection.");
            }
        }
        JSONArray notes = CircuitNotes.read(outer);
        if (notes == null)
            throw new IOException("Cannot check note arrows in this circuit.");
        for (int i = 0; i < notes.length(); i++)
            if (notes.getJSONObject(i).has("arrow"))
                throw new IOException("Remove note arrows first. Their targets could move.");
    }

    private void partition(Net net, Set<Wire> wires) throws IOException {
        Port port = new Port(net);
        for (Pin pin : net.getPins()) {
            boolean in = selected.contains(owners.get(pin));
            (in ? port.internal : port.external).add(pin.getPos());
            if (pin.getDirection() == Pin.Direction.both)
                throw new IOException("Bidirectional pins cannot be split.");
            if (pin.getDirection() == Pin.Direction.output) {
                if (port.driver != null)
                    throw new IOException("A net has several drivers. Use one driver per net.");
                port.driver = pin;
                port.output = in;
            }
        }
        List<Wire> lines = net.getWires();
        if (port.internal.isEmpty()) {
            if (lines != null && lines.stream().anyMatch(wires::contains))
                throw new IOException("A selected wire has no selected part. Deselect it.");
            outside.keep(net);
            return;
        }
        if (port.driver == null)
            throw new IOException("A selected net has no driver.");
        if (lines != null)
            outer.getWires().removeAll(lines);
        if (port.external.isEmpty()) {
            if (lines != null)
                inner.getWires().addAll(lines);
            inside.keep(net);
        } else {
            ports.add(port);
        }
    }

    void create(String name) throws Exception {
        if (!name.matches("[\\p{L}0-9_][\\p{L}0-9_ -]{0,63}") || name.endsWith(" ")
                || name.toUpperCase(Locale.ROOT).matches("CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]"))
            throw new IOException("Use a name of up to 64 letters, digits, spaces, underscores or hyphens, without .dig.");
        File file = new File(doc.getFile().getParentFile(), name + ".dig");
        doc.getLibrary().updateEntries();
        if (doc.getLibrary().getElementNodeOrNull(file.getName()) != null || file.exists())
            throw new IOException("A circuit named " + file.getName() + " already exists.");
        layout(file);
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        inner.save(data);
        Files.write(file.toPath(), data.toByteArray(), StandardOpenOption.CREATE_NEW);
        doc.getLibrary().updateEntries();
        doc.modify(new Modification<Circuit>() {
            @Override
            public void modify(Circuit circuit) {
                Circuit copy = outer.createDeepCopy();
                circuit.getElements().clear();
                circuit.getElements().addAll(copy.getElements());
                circuit.getWires().clear();
                circuit.add(copy.getWires());
            }

            @Override
            public String toString() {
                return "Create " + file.getName();
            }
        });
        doc.partsRenumbered();
    }

    private void layout(File file) throws Exception {
        ports.sort(Comparator.comparing(p -> p.internal.stream().min(ORDER).get(), ORDER));
        Set<String> used = new HashSet<>();
        Map<String, Port> byName = new HashMap<>();
        int left = selected.stream().mapToInt(e -> e.getMinMax(false).getMin().x).min().getAsInt();
        int right = selected.stream().mapToInt(e -> e.getMinMax(false).getMax().x).max().getAsInt();
        int top = ports.get(0).internal.stream().min(ORDER).get().y;
        int inputs = top;
        int outputs = top;
        for (Port port : ports) {
            String base = label(port);
            String label = base;
            for (int i = 2; !used.add(label.toLowerCase(Locale.ROOT)); i++)
                label = base + "_" + i;
            byName.put(label, port);
            int y = Math.max(port.output ? outputs : inputs, port.internal.stream().min(ORDER).get().y);
            if (port.output)
                outputs = y + 40;
            else
                inputs = y + 40;
            Vector end = new Vector(grid(port.output ? right + 100 : left - 100), y);
            VisualElement io = new VisualElement(port.output ? "Out" : "In").setPos(end).setShapeFactory(doc.getShapeFactory());
            io.getElementAttributes().set(Keys.LABEL, label).set(Keys.BITS, port.driver.getValue().getBits());
            inner.add(io);
            inside.connect(port.net, end, port.internal);
        }
        inside.verify();
        new ModelCreator(inner.createDeepCopy(), doc.getLibrary()).createModel(false);

        addBlock(file, left, top, byName);
    }

    // Ask Digital for the real pin positions before the file exists.
    private void addBlock(File file, int left, int top, Map<String, Port> byName) throws Exception {
        ElementTypeDescription type = ElementLibrary.createCustomDescription(file, inner, doc.getLibrary());
        ElementLibrary preview = new ElementLibrary() {
            @Override
            public ElementTypeDescription getElementType(String elementName) throws ElementNotFoundException {
                return file.getName().equals(elementName) ? type : super.getElementType(elementName);
            }
        };
        VisualElement block = new VisualElement(file.getName()).setShapeFactory(new ShapeFactory(preview))
                .setPos(new Vector(grid(left), top));
        outer.add(block);
        for (Pin pin : block.getPins()) {
            Port port = byName.get(pin.getName());
            outside.connect(port.net, pin.getPos(), port.external);
        }
        outside.verify();
        new ModelCreator(outer.createDeepCopy(), preview).createModel(false);
        block.setShapeFactory(doc.getShapeFactory());
    }

    private static int grid(int position) {
        return Math.round(position / 20f) * 20;
    }

    private String label(Port port) {
        for (Pin pin : port.net.getPins()) {
            VisualElement part = owners.get(pin);
            if (part.getElementName().equals(port.output ? "Out" : "In")) {
                String label = part.getElementAttributes().getLabel().trim();
                if (!label.isEmpty())
                    return label;
            }
        }
        String label = owners.get(port.driver).getElementAttributes().getLabel().trim();
        return label.isEmpty() ? (port.output ? "Y" : "A") : label;
    }

    private static final class Port {
        private final Net net;
        private final List<Vector> internal = new ArrayList<>();
        private final List<Vector> external = new ArrayList<>();
        private Pin driver;
        private boolean output;

        private Port(Net net) {
            this.net = net;
        }
    }
}
