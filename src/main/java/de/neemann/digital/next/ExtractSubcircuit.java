/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.Element;
import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.element.ElementTypeDescription;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.memory.ProgramCounter;
import de.neemann.digital.core.memory.ProgramMemory;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Pins;
import de.neemann.digital.draw.elements.Tunnel;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.library.ElementLibrary;
import de.neemann.digital.draw.library.ElementNotFoundException;
import de.neemann.digital.draw.library.ElementTypeDescriptionCustom;
import de.neemann.digital.draw.model.ModelCreator;
import de.neemann.digital.draw.model.ModelEntry;
import de.neemann.digital.draw.model.Net;
import de.neemann.digital.draw.model.NetList;
import de.neemann.digital.draw.shapes.ShapeFactory;
import de.neemann.digital.undo.Modification;
import de.neemann.digital.lang.Lang;
import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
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
    private static final List<String> SUPPORTED = Arrays.asList("And", "NAnd", "Or", "NOr", "XOr", "XNOr",
            "Not", "Splitter", "Multiplexer", "Demultiplexer", "Const", "Ground", "VDD",
            "Register", "RegisterFile", "BlockRAMDualPort", "Counter", "CounterPreset",
            "D_FF", "D_FF_AS", "JK_FF", "JK_FF_AS", "T_FF", "RS_FF");
    private static final Comparator<Vector> ORDER = Comparator.comparingInt((Vector v) -> v.y).thenComparingInt(v -> v.x);
    private final DocumentSession doc;
    private final Circuit outer;
    private final Circuit inner = new Circuit();
    private final Map<Pin, VisualElement> owners = new IdentityHashMap<>();
    private final Set<Pin> movingPins = new HashSet<>();
    private final Set<VisualElement> nested = new HashSet<>();
    private final List<Port> ports = new ArrayList<>();
    private final SubcircuitWiring outside;
    private final SubcircuitWiring inside;
    private final Set<VisualElement> selected;

    private final List<VisualElement> kept = new ArrayList<>();
    private final Set<String> names = new HashSet<>();
    private boolean tunnels;
    private File file;

    ExtractSubcircuit(DocumentSession doc, ItemSelection selection) throws Exception {
        this.doc = doc;
        if (doc.getFile() == null || !doc.getFile().isFile())
            throw new IOException("extractSave");
        outer = doc.getCircuit().createDeepCopy();
        outside = new SubcircuitWiring(outer, doc.getShapeFactory());
        inside = new SubcircuitWiring(inner, doc.getShapeFactory());
        selected = new HashSet<>(selection.getElements(outer));
        checkParts();
        partition();
        if (ports.isEmpty())
            throw new IOException("extractDisconnected");
        for (VisualElement part : outer.getElements())
            if (selected.contains(part))
                inner.add(part);
        outer.getElements().removeAll(selected);
        inside.markExistingParts();
        outside.markExistingParts();
    }

    JSONArray kept() {
        JSONArray result = new JSONArray();
        for (VisualElement part : kept)
            if (outer.getElements().contains(part))
                result.put(part.getElementName());
        return result;
    }

    boolean addedTunnels() {
        return tunnels;
    }

    /**
     * @return the new file
     */
    File file() {
        return file;
    }

    private void checkParts() throws IOException, ElementNotFoundException {
        if (outer.getAttributes().get(Keys.LOCKED_MODE))
            throw new IOException("extractLocked");
        if (outer.getAttributes().get(Keys.IS_GENERIC))
            throw new IOException("extractGeneric");
        for (VisualElement part : outer.getElements()) {
            String name = part.getElementName();
            if (part.equalsDescription(Tunnel.DESCRIPTION))
                names.add(part.getElementAttributes().get(Keys.NETNAME).trim().toLowerCase(Locale.ROOT));
            if (!selected.contains(part))
                continue;
            if (Arrays.asList("In", "Out", "Clock", "Text", "Testcase", "Tunnel").contains(name)) {
                selected.remove(part);
                kept.add(part);
                continue;
            }
            ElementAttributes attributes = part.getElementAttributes();
            if (attributes.isProgramMemory())
                throw refusal("extractProgram", part);
            if (attributes.get(Keys.IS_PROGRAM_COUNTER))
                throw refusal("extractCounter", part);
            if (attributes.get(Keys.VALUE_IS_PROBE))
                throw refusal("extractProbe", part);
            if (doc.getLibrary().getElementType(name) instanceof ElementTypeDescriptionCustom)
                nested.add(part);
            else if (name.startsWith("RAM"))
                throw refusal("extractRam", part);
            else if (name.equals("Driver") || name.equals("DriverInvSel"))
                throw refusal("extractBus", part);
            else if (!SUPPORTED.contains(name))
                throw refusal("extractUnsupported", part);
        }
        if (selected.isEmpty())
            throw new IOException("extractSelect");
        JSONArray notes = CircuitNotes.read(outer);
        if (notes == null)
            throw new IOException("extractNotes");
        for (int i = 0; i < notes.length(); i++)
            if (notes.getJSONObject(i).has("arrow"))
                throw new IOException("extractArrows");
    }

    private IOException refusal(String key, VisualElement part) {
        String name = part.getElementName();
        String translated = Lang.getNull("elem_" + name);
        String label = part.getElementAttributes().getLabel().trim();
        String title = translated == null ? name : translated;
        return new IOException(key + ":" + (label.isEmpty() ? title : title + " (" + label + ")"));
    }

    private IOException refusal(String key, Net net) {
        VisualElement part = net.getPins().stream().map(owners::get).filter(selected::contains).findFirst().get();
        return refusal(key, part);
    }

    // ModelCreator flattens subcircuits. Route only the physical pins in this file.
    // Use the flattened model to check the actual signal behind a subcircuit pin.
    private void partition() throws Exception {
        NetList physical = new NetList(outer);
        NetList flat = new NetList(outer);
        // Flattening replaces custom pins with their internal drivers and readers.
        // Keep the parent nets before child coordinates enter the same net list.
        Map<Vector, Net> signals = new HashMap<>();
        for (VisualElement part : selected)
            for (Pin pin : part.getPins())
                signals.put(pin.getPos(), flat.getNetOfPos(pin.getPos()));
        ModelCreator model = new ModelCreator(outer, doc.getLibrary(), false, flat, "", 0, null);
        Map<VisualElement, Pins> pins = new IdentityHashMap<>();
        for (ModelEntry entry : model) {
            VisualElement owner = entry.getContainingVisualElement();
            if (selected.contains(owner)) {
                Element element = entry.getElement();
                if (element instanceof ProgramMemory && ((ProgramMemory) element).isProgramMemory())
                    throw refusal("extractProgram", owner);
                if (element instanceof ProgramCounter && ((ProgramCounter) element).isProgramCounter())
                    throw refusal("extractCounter", owner);
                entry.getPins().forEach(movingPins::add);
            }
            pins.put(entry.getVisualElement(), entry.getPins());
        }
        Set<Net> active = new HashSet<>();
        flat.forEach(active::add);
        for (VisualElement part : outer.getElements()) {
            Pins local = pins.containsKey(part) ? pins.get(part) : part.getPins();
            for (Pin pin : local) {
                owners.put(pin, part);
                physical.add(pin);
            }
        }
        for (Pin pin : owners.keySet())
            if (physical.getNetOfPin(pin) == null)
                (selected.contains(owners.get(pin)) ? inside : outside).unused(pin.getPos());
        for (Net net : physical) {
            Pin contact = net.getPins().stream().filter(p -> selected.contains(owners.get(p))).findFirst().orElse(null);
            if (contact == null)
                outside.keep(net);
            else {
                Net signal = signals.get(contact.getPos());
                if (!active.contains(signal))
                    throw refusal("extractPassThrough", net);
                partition(net, signal);
            }
        }
        model.createModel(false).close();
        for (Port port : ports)
            if (port.reader != null)
                port.bits = port.reader.getValue().getBits();
    }

    private void partition(Net net, Net signal) throws IOException {
        Port port = new Port(net);
        port.reader = readOnlyContact(net, signal);
        for (Pin pin : net.getPins()) {
            boolean in = selected.contains(owners.get(pin));
            (in ? port.internal : port.external).add(pin.getPos());
            if (port.reader != null)
                continue;
            if (pin.getDirection() == Pin.Direction.both)
                throw refusal("extractBus", net);
            if (pin.getDirection() == Pin.Direction.output) {
                if (port.driver != null)
                    throw refusal("extractDrivers", net);
                port.driver = pin;
                port.output = in;
            }
        }
        if (port.reader == null)
            checkDriver(port, signal);
        List<Wire> lines = net.getWires();
        if (lines != null)
            outer.getWires().removeAll(lines);
        // Tunnels on a net entirely inside the selection must move with both gates.
        if (net.getPins().stream().allMatch(pin -> selected.contains(owners.get(pin))
                || owners.get(pin).equalsDescription(Tunnel.DESCRIPTION))) {
            for (Pin pin : net.getPins())
                selected.add(owners.get(pin));
            if (lines != null)
                inner.getWires().addAll(lines);
            inside.keep(net);
        } else {
            for (Pin pin : net.getPins()) {
                VisualElement part = owners.get(pin);
                Vector pos = pin.getPos();
                if (part.equalsDescription(Tunnel.DESCRIPTION) && port.internal.contains(pos)
                        && Collections.frequency(port.external, pos) == 1
                        && (lines == null || lines.stream().noneMatch(w -> w.p1.equals(pos) || w.p2.equals(pos)))) {
                    // The block pin replaces this tunnel. Nothing else holds it in the parent.
                    outer.getElements().remove(part);
                    port.external.remove(pos);
                }
            }
            ports.add(port);
        }
    }

    // A library chip can read a bus whose source looks like an input on the package.
    // Any part can read a tri-state output, for example the instruction from a ROM.
    // Only take a read-only tap if flattening proves that every moved contact is a reader.
    private Pin readOnlyContact(Net net, Net signal) throws IOException {
        boolean triState = signal.getPins().stream().anyMatch(pin -> pin.getDirection() == Pin.Direction.output
                && pin.getValue() != null && pin.getValue().isHighZ());
        for (Pin pin : net.getPins())
            if (selected.contains(owners.get(pin))
                    && (!triState && !nested.contains(owners.get(pin)) || pin.getDirection() != Pin.Direction.input))
                return null;
        Pin reader = null;
        for (Pin pin : signal.getPins())
            if (movingPins.contains(pin)) {
                if (pin.getDirection() != Pin.Direction.input || pin.isSwitchPin())
                    throw refusal("extractBus", net);
                reader = pin;
            }
        return reader;
    }

    private void checkDriver(Port port, Net signal) throws IOException {
        if (port.driver == null)
            throw refusal("extractNoDriver", port.net);
        for (Pin pin : signal.getPins()) {
            if (pin.getDirection() == Pin.Direction.both || pin.isSwitchPin())
                throw refusal("extractBus", port.net);
            if (pin.getDirection() == Pin.Direction.output) {
                if (port.bits != 0)
                    throw refusal("extractDrivers", port.net);
                if (pin.getValue() == null || pin.getValue().isHighZ() || pin.getValue().getDirection() == Pin.Direction.both)
                    throw refusal("extractBus", port.net);
                port.bits = pin.getValue().getBits();
            }
        }
        if (port.bits == 0)
            throw refusal("extractNoDriver", port.net);
    }

    void create(String name, String label) throws Exception {
        if (!name.matches("[\\p{L}0-9_][\\p{L}0-9_ -]{0,63}") || name.endsWith(" ")
                || name.toUpperCase(Locale.ROOT).matches("CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]"))
            throw new IOException("extractInvalid");
        file = new File(doc.getFile().getParentFile(), name + ".dig");
        doc.getLibrary().updateEntries();
        if (doc.getLibrary().getElementNodeOrNull(file.getName()) != null || file.exists())
            throw new IOException("extractExists:" + file.getName());
        layout(file);
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        inner.save(data);
        try {
            Files.write(file.toPath(), data.toByteArray(), StandardOpenOption.CREATE_NEW);
        } catch (FileAlreadyExistsException existing) {
            throw new IOException("extractExists:" + file.getName());
        } catch (IOException failure) {
            throw new IOException("extractWrite");
        }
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
                return label;
            }
        });
        doc.partsRenumbered();
    }

    private void layout(File file) throws Exception {
        ports.sort(Comparator.comparing(Port::anchor, ORDER));
        Set<String> used = new HashSet<>();
        Map<String, Port> byName = new HashMap<>();
        int left = selected.stream().mapToInt(e -> e.getMinMax(false).getMin().x).min().getAsInt();
        int right = selected.stream().mapToInt(e -> e.getMinMax(false).getMax().x).max().getAsInt();
        int top = ports.get(0).anchor().y;
        int inputs = top;
        int outputs = top;
        for (Port port : ports) {
            String base = label(port);
            String label = base;
            for (int i = 2; !used.add(label.toLowerCase(Locale.ROOT)); i++)
                label = base + "_" + i;
            byName.put(label, port);
            String baseName = file.getName().substring(0, file.getName().length() - 4) + "_" + label;
            port.link = baseName;
            for (int i = 2; !names.add(port.link.toLowerCase(Locale.ROOT)); i++)
                port.link = baseName + "_" + i;
            int y = Math.max(port.output ? outputs : inputs, port.anchor().y);
            if (port.output)
                outputs = y + 40;
            else
                inputs = y + 40;
            Vector end = new Vector(grid(port.output ? right + 100 : left - 100), y);
            VisualElement io = new VisualElement(port.output ? "Out" : "In").setPos(end).setShapeFactory(doc.getShapeFactory());
            io.getElementAttributes().set(Keys.LABEL, label).set(Keys.BITS, port.bits);
            inner.add(io);
            port.end = end;
        }
        inside.start();
        for (Port port : ports)
            inside.connect(port.net, port.end, port.internal);
        if (!inside.valid()) {
            // Keep short, straight connections even if another port needs tunnels.
            if (!linkInside(true) && !linkInside(false))
                throw new IOException("extractRoute");
            tunnels = true;
        }
        new ModelCreator(inner.createDeepCopy(), doc.getLibrary()).createModel(false).close();

        addBlock(file, left, top, byName);
    }

    private boolean linkInside(boolean keepStraight) {
        inside.reset();
        for (Port port : ports) {
            if (keepStraight && port.internal.size() == 1 && port.internal.get(0).y == port.end.y) {
                inside.connect(port.net, port.end, port.internal);
                continue;
            }
            inside.link(port.net, port.end, port.internal, port.link, port.output);
            for (Vector pos : new HashSet<>(port.internal))
                inside.tunnel(pos, port.link, !port.output);
        }
        return inside.valid();
    }

    // Ask Digital for the real pin positions before the file exists.
    private void addBlock(File file, int left, int top, Map<String, Port> byName) throws Exception {
        ElementTypeDescription type = ElementLibrary.createCustomDescription(file, inner, doc.getLibrary());
        ElementLibrary preview = new ElementLibrary() {
            @Override
            public ElementTypeDescription getElementType(String elementName) throws ElementNotFoundException {
                return file.getName().equals(elementName) ? type : doc.getLibrary().getElementType(elementName);
            }
        };
        VisualElement block = new VisualElement(file.getName()).setShapeFactory(new ShapeFactory(preview));
        // A pre-existing tunnel only requires a link on its own net.
        boolean labeled = false;
        for (Port port : ports)
            if (!port.net.getLabels().isEmpty()) {
                labeled = true;
                restoreWires(port);
            }
        for (boolean links : new boolean[]{false, true}) {
            if (links)
                for (Port port : ports)
                    if (port.net.getLabels().isEmpty()) {
                        restoreWires(port);
                        outside.tunnel(port.internal.get(0), port.link, !port.output);
                    }
            outside.start();
            for (Vector pos : SubcircuitWiring.positions(outer, new Vector(grid(left), top))) {
                outside.reset();
                block.setPos(pos);
                if (!outside.free(block, links))
                    continue;
                outer.add(block);
                for (Pin pin : block.getPins()) {
                    Port port = byName.get(pin.getName());
                    if (links || !port.net.getLabels().isEmpty())
                        linkOutside(port, pin.getPos());
                    else
                        outside.connect(port.net, pin.getPos(), port.external);
                }
                if (!outside.valid() || outside.crosses(block))
                    continue;
                new ModelCreator(outer.createDeepCopy(), preview).createModel(false).close();
                block.setShapeFactory(doc.getShapeFactory());
                tunnels |= links || labeled;
                return;
            }
            outside.reset();
        }
        throw new IOException("extractRoute");
    }

    private void restoreWires(Port port) {
        if (port.net.getWires() != null)
            outer.getWires().addAll(port.net.getWires());
    }

    private void linkOutside(Port port, Vector end) {
        String label = port.net.getLabels().stream().sorted().findFirst().orElse(port.link);
        outside.link(port.net, end, port.external, label, !port.output);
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
        if (port.reader != null)
            return port.net.getPins().stream().filter(p -> selected.contains(owners.get(p)))
                    .map(Pin::getName).findFirst().orElse("A");
        String label = owners.get(port.driver).getElementAttributes().getLabel().trim();
        return label.isEmpty() ? (port.output ? "Y" : "A") : label;
    }

    private static final class Port {
        private final Net net;
        private final List<Vector> internal = new ArrayList<>();
        private final List<Vector> external = new ArrayList<>();
        private Pin driver;
        private Pin reader;
        private boolean output;
        private int bits;
        private Vector end;
        private String link;

        // Feedback can reach a reader above the output that drives it.
        private Vector anchor() {
            return output ? driver.getPos() : Collections.min(internal, ORDER);
        }

        private Port(Net net) {
            this.net = net;
        }
    }
}
