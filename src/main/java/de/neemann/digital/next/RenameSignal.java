/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.element.Key;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.io.In;
import de.neemann.digital.core.io.Out;
import de.neemann.digital.core.wiring.Clock;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.PinException;
import de.neemann.digital.draw.elements.Tunnel;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.library.LibraryNode;
import de.neemann.digital.draw.model.Net;
import de.neemann.digital.draw.model.NetList;
import de.neemann.digital.testing.TestCaseDescription;
import de.neemann.digital.testing.TestCaseElement;
import de.neemann.digital.undo.Modification;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Renames a signal at all its places in one step: all tunnels of the net, the labeled input or output on it,
 * the names in the test cases, the order of the measured values and the pin of the own symbol.
 */
final class RenameSignal {
    private final Circuit circuit;
    private final int element;
    private final String oldName;
    private final String newName;
    private final NetList nets;
    private final Net net;

    private final ArrayList<Integer> tunnels = new ArrayList<>();
    private final ArrayList<Integer> parts = new ArrayList<>();
    private final LinkedHashMap<Integer, TestCaseDescription> tests = new LinkedHashMap<>();
    private final ArrayList<String> brokenTests = new ArrayList<>();
    private boolean order;
    private boolean symbol;
    private boolean sameNameElsewhere;
    private boolean joins;
    /** Why the new name is not possible: "empty", "used" or "test". */
    private String error;
    private String errorAt = "";

    private RenameSignal(DocumentSession doc, int element, String newName) {
        circuit = doc.getCircuit();
        this.element = element;
        this.newName = newName.trim();
        VisualElement ve = circuit.getElements().get(element);
        oldName = nameOf(ve);
        nets = createNets();
        net = findNet(ve);
        if (oldName.isEmpty())
            return;
        findParts();
        checkName();
        if (!parts.isEmpty())
            findUses();
    }

    /**
     * Registers the request handlers
     *
     * @param sidecar  the sidecar
     * @param handlers the handler map
     */
    static void register(Sidecar sidecar, Map<String, Sidecar.Handler> handlers) {
        handlers.put("rename.plan", p -> new RenameSignal(sidecar.doc(p), p.getInt("element"), p.getString("name")).toJson());
        handlers.put("rename.files", p -> new JSONObject().put("files", findFiles(sidecar.doc(p), p.getInt("element"))));
        handlers.put("rename.apply", p -> {
            DocumentSession d = sidecar.editable(p);
            RenameSignal r = new RenameSignal(d, p.getInt("element"), p.getString("name"));
            if (r.oldName.isEmpty() || r.error != null || (r.joins && !p.optBoolean("join")))
                throw new IllegalStateException("The signal can not get this name.");
            if (r.newName.equals(r.oldName))
                return sidecar.snapshot(d);
            d.modify(r.createModification(p.optString("label", "rename")));
            return sidecar.snapshot(d);
        });
    }

    private JSONObject toJson() {
        JSONObject o = new JSONObject()
                .put("old", oldName)
                .put("tunnels", tunnels.size())
                .put("parts", parts.size())
                .put("tests", tests.size())
                .put("brokenTests", new JSONArray(brokenTests))
                .put("order", order)
                .put("symbol", symbol)
                .put("sameNameElsewhere", sameNameElsewhere)
                .put("joins", joins);
        if (error != null)
            o.put("error", error).put("errorAt", errorAt);
        return o;
    }

    private static boolean isTunnel(VisualElement ve) {
        return ve.equalsDescription(Tunnel.DESCRIPTION);
    }

    private static boolean isPin(VisualElement ve) {
        return ve.equalsDescription(In.DESCRIPTION) || ve.equalsDescription(Out.DESCRIPTION) || ve.equalsDescription(Clock.DESCRIPTION);
    }

    /** An input that can be high impedance also reads its net. */
    private static boolean isTwoWay(VisualElement ve) {
        return ve.equalsDescription(In.DESCRIPTION) && ve.getPins().get(0).getDirection() == Pin.Direction.both;
    }

    /** Empty if the part has no signal, for example a test case. */
    private static String nameOf(VisualElement ve) {
        if (isTunnel(ve))
            return ve.getElementAttributes().get(Keys.NETNAME).trim();
        return ve.equalsDescription(TestCaseElement.DESCRIPTION) || ve.getPins().size() == 0 ? "" : ve.getElementAttributes().getLabel();
    }

    /** Null if a tunnel has no wire. Then only the names count. */
    private NetList createNets() {
        try {
            return new NetList(circuit);
        } catch (PinException e) {
            return null;
        }
    }

    private Net findNet(VisualElement ve) {
        if (nets == null || !(isTunnel(ve) || isPin(ve)) || ve.getPins().size() == 0)
            return null;
        Pin pin = ve.getPins().get(0);
        for (Net n : nets)
            if (n.contains(pin.getPos()))
                return n;
        return null;
    }

    private void findParts() {
        boolean startsAtTunnel = isTunnel(circuit.getElements().get(element));
        for (int i = 0; i < circuit.getElements().size(); i++) {
            VisualElement ve = circuit.getElements().get(i);
            if (!nameOf(ve).equals(oldName))
                continue;
            boolean sameNet = net != null && findNet(ve) == net;
            if (isTunnel(ve) && (startsAtTunnel || sameNet))
                tunnels.add(i);
            else if (!isTunnel(ve) && (i == element || (isPin(ve) && sameNet)))
                parts.add(i);
            else if (!isTunnel(ve))
                sameNameElsewhere = true;
        }
    }

    private void checkName() {
        if (newName.isEmpty())
            error = "empty";
        if (newName.isEmpty() || newName.equals(oldName))
            return;
        for (VisualElement ve : circuit.getElements()) {
            if (!nameOf(ve).equals(newName))
                continue;
            if (isTunnel(ve))
                joins |= !tunnels.isEmpty() && (net == null || findNet(ve) != net);
            else if (!parts.isEmpty())
                error = "used";
        }
    }

    /** Finds the names outside of the parts. If another part has the same name, they can belong to that part. */
    private void findUses() {
        // Only pins are in the symbol. A gate with the same name does not matter.
        symbol = parts.stream().anyMatch(i -> isPin(circuit.getElements().get(i)))
                && circuit.getElements().stream().filter(ve -> isPin(ve) && nameOf(ve).equals(oldName)).count() == parts.size()
                && circuit.getAttributes().get(Keys.CUSTOM_SHAPE).hasPin(oldName);
        if (sameNameElsewhere)
            return;
        boolean twoWay = parts.stream().anyMatch(i -> isTwoWay(circuit.getElements().get(i)));
        // Old files have no order.
        order = circuit.getMeasurementOrdering() != null && circuit.getMeasurementOrdering().contains(oldName);
        for (int i = 0; i < circuit.getElements().size(); i++) {
            VisualElement ve = circuit.getElements().get(i);
            if (!ve.equalsDescription(TestCaseElement.DESCRIPTION))
                continue;
            String text = ve.getElementAttributes().get(Keys.TESTDATA).getDataString();
            TestNames names = new TestNames(text, oldName, newName, twoWay);
            if (!names.isUsed())
                continue;
            String label = ve.getElementAttributes().getLabel();
            if (!TestNames.parses(text))
                brokenTests.add(label);
            else if (error != null || newName.equals(oldName))
                tests.put(i, null);
            else if (names.isPossible())
                tests.put(i, createTest(names.rename()));
            else {
                error = "test";
                errorAt = label;
            }
        }
    }

    private static TestCaseDescription createTest(String text) {
        try {
            return new TestCaseDescription(text);
        } catch (Exception e) {
            // isPossible has parsed this text
            throw new IllegalStateException(e);
        }
    }

    private Modification<Circuit> createModification(String label) {
        ElementAttributes attributes = null;
        if (symbol) {
            attributes = new ElementAttributes(circuit.getAttributes());
            attributes.set(Keys.CUSTOM_SHAPE, attributes.get(Keys.CUSTOM_SHAPE).renamePin(oldName, newName));
        }
        ArrayList<String> names = null;
        if (order) {
            names = new ArrayList<>(circuit.getMeasurementOrdering());
            names.replaceAll(n -> n.equals(oldName) ? newName : n);
        }
        return new Apply(label, this, attributes, names);
    }

    // ---------- other files ----------

    /** Finds the circuits in the folder that contain this circuit as a part. Their wires stay connected, because pins have an order. */
    private static JSONArray findFiles(DocumentSession doc, int element) {
        JSONArray result = new JSONArray();
        VisualElement ve = doc.getCircuit().getElements().get(element);
        File own = doc.getFile();
        if (own == null)
            return result;
        String name = nameOf(ve);
        // An input can start at a tunnel of the same net.
        RenameSignal r = new RenameSignal(doc, element, name);
        if (r.parts.stream().noneMatch(i -> isPin(doc.getCircuit().getElements().get(i))))
            return result;
        ArrayList<File> files = new ArrayList<>();
        doc.getLibrary().getCustomNode().traverse(n -> addFile(files, n));
        // The library starts at the folder of this file. A circuit is often in a folder below the one that uses it.
        File parent = own.getAbsoluteFile().getParentFile().getParentFile();
        File[] above = parent == null ? null : parent.listFiles(f -> f.isFile() && f.getName().endsWith(".dig"));
        if (above != null)
            files.addAll(Arrays.asList(above));
        TreeSet<File> sorted = new TreeSet<>(files);
        sorted.remove(own);
        String tag = ">" + own.getName() + "</elementName>";
        for (File f : sorted) {
            try {
                if (!unescape(Files.readString(f.toPath(), StandardCharsets.UTF_8)).contains(tag))
                    continue;
                result.put(new JSONObject().put("path", f.getPath()).put("inverted", isInverted(doc, f, own.getName(), name)));
            } catch (IOException e) {
                // A file that can not be read is not a usable circuit.
                continue;
            }
        }
        return result;
    }

    private static String unescape(String xml) {
        return xml.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
    }

    private static void addFile(List<File> files, LibraryNode node) {
        if (node.isLeaf() && node.getFile() != null && node.getFile().getName().endsWith(".dig"))
            files.add(node.getFile());
    }

    /** The parent file stores the names of inverted inputs. With another name the input is not inverted any more. */
    private static boolean isInverted(DocumentSession doc, File file, String part, String pin) throws IOException {
        for (VisualElement ve : Circuit.loadCircuit(file, doc.getShapeFactory()).getElements())
            if (ve.getElementName().equals(part) && ve.getElementAttributes().get(Keys.INVERTER_CONFIG).contains(pin))
                return true;
        return false;
    }

    private static final class Apply implements Modification<Circuit> {
        private final String label;
        private final RenameSignal rename;
        private final ElementAttributes attributes;
        private final List<String> order;

        private Apply(String label, RenameSignal rename, ElementAttributes attributes, List<String> order) {
            this.label = label;
            this.rename = rename;
            this.attributes = attributes;
            this.order = order;
        }

        @Override
        public void modify(Circuit c) {
            for (int i : rename.tunnels)
                set(c, i, Keys.NETNAME, rename.newName);
            for (int i : rename.parts)
                set(c, i, Keys.LABEL, rename.newName);
            for (Map.Entry<Integer, TestCaseDescription> e : rename.tests.entrySet())
                set(c, e.getKey(), Keys.TESTDATA, new TestCaseDescription(e.getValue()));
            if (order != null)
                c.setMeasurementOrdering(new ArrayList<>(order));
            if (attributes != null)
                c.getAttributes().getValuesFrom(attributes);
        }

        private static <V> void set(Circuit c, int element, Key<V> key, V value) {
            c.getElements().get(element).getElementAttributes().set(key, value);
        }

        @Override
        public String toString() {
            return label;
        }
    }
}
