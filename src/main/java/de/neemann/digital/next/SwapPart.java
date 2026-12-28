/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.element.Key;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.element.PinDescription;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.model.InverterConfig;
import de.neemann.digital.undo.Modification;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Swaps parts for related ones, for example an AND for a NAND. Pins with the same name and direction stay
 * connected, and settings that both parts have stay. {@link SwapLayout} finds the place and the wires.
 */
final class SwapPart {
    private static final String MUX = "Multiplexer";
    private static final int MAX_SELECTOR_BITS = 4;
    /** Parts that can be swapped for each other. */
    private static final List<List<String>> GROUPS = Arrays.asList(
            Arrays.asList("And", "NAnd", "Or", "NOr", "XOr", "XNOr"),
            Arrays.asList("D_FF", "D_FF_AS", "Register", "JK_FF", "JK_FF_AS", "T_FF", "RS_FF", "RS_FF_AS"),
            Arrays.asList("Counter", "CounterPreset"),
            Arrays.asList("Add", "Sub"),
            Arrays.asList("Driver", "DriverInvSel"),
            Arrays.asList("PullUp", "PullDown"),
            Arrays.asList("In", "Clock", "Const", "Ground", "VDD", "Button", "DipSwitch"),
            Arrays.asList("Out", "LED", "Probe"),
            Arrays.asList(MUX),
            Arrays.asList("Demultiplexer", "Decoder"));

    /** The pins of a circuit that is used as a part. Tests set the inputs by these names too. */
    private static final List<String> INPUTS = Arrays.asList("In", "Clock");
    private static final String OUTPUT = "Out";

    private final DocumentSession doc;
    private final int[] indices;

    private SwapPart(DocumentSession doc, JSONArray elements) {
        this.doc = doc;
        indices = new int[elements.length()];
        for (int i = 0; i < indices.length; i++)
            indices[i] = elements.getInt(i);
    }

    /**
     * Registers the request handlers
     *
     * @param sidecar  the sidecar
     * @param handlers the handler map
     */
    static void register(Sidecar sidecar, Map<String, Sidecar.Handler> handlers) {
        handlers.put("swap.names", p -> {
            JSONArray names = new JSONArray();
            for (List<String> group : GROUPS)
                names.putAll(group);
            return new JSONObject().put("names", names);
        });
        handlers.put("swap.options", p -> {
            SwapPart swap = new SwapPart(sidecar.doc(p), p.getJSONArray("elements"));
            VisualElement first = swap.first();
            JSONArray options = swap.describeOptions();
            // Without options the type can be a subcircuit whose file is missing.
            String label = first == null ? "" : first.getElementName();
            return new JSONObject()
                    .put("label", options.isEmpty() ? label : swap.doc.getType(first).getTranslatedName())
                    .put("options", options);
        });
        handlers.put("swap.apply", p -> {
            DocumentSession d = sidecar.editable(p);
            Target target = new Target(p.getString("name"), p.optInt("selectorBits", 0));
            Result r = new SwapPart(d, p.getJSONArray("elements")).swap(target);
            if (r == null || r.wires == null)
                throw new IllegalStateException("The wires can not stay connected.");
            d.modify(new Apply(p.optString("label", "swap"), r));
            return sidecar.snapshot(d);
        });
    }

    private JSONArray describeOptions() throws Exception {
        JSONArray options = new JSONArray();
        VisualElement first = first();
        if (first == null)
            return options;
        for (Target t : targets(first)) {
            Result r = swap(t);
            if (r == null)
                continue;
            VisualElement icon = doc.createElement(t.name, null);
            if (t.selectorBits > 0)
                icon.getElementAttributes().set(Keys.SELECTOR_BITS, t.selectorBits);
            options.put(new JSONObject()
                    .put("name", t.name)
                    .put("label", doc.getType(icon).getTranslatedName())
                    .put("selectorBits", t.selectorBits)
                    .put("icon", SnapshotRenderer.renderStandalone(icon))
                    .put("fits", r.wires != null)
                    .put("loose", new JSONArray(r.loosePins))
                    .put("looseWires", new JSONArray(r.looseWires))
                    .put("open", new JSONArray(r.openPins))
                    .put("lost", new JSONArray(r.lostSettings))
                    .put("lostInputs", new JSONArray(r.lostInputs))
                    .put("lostOutputs", new JSONArray(r.lostOutputs)));
        }
        return options;
    }

    /** The first selected part, or null if the selected parts are not all of the same type. */
    private VisualElement first() {
        List<VisualElement> all = doc.getCircuit().getElements();
        VisualElement first = null;
        for (int i : indices) {
            VisualElement ve = all.get(i);
            if (first != null && !first.getElementName().equals(ve.getElementName()))
                return null;
            if (first == null)
                first = ve;
        }
        return first;
    }

    private static List<Target> targets(VisualElement ve) {
        ArrayList<Target> targets = new ArrayList<>();
        for (List<String> group : GROUPS) {
            if (!group.contains(ve.getElementName()))
                continue;
            for (String name : group)
                if (!name.equals(ve.getElementName()))
                    targets.add(new Target(name, 0));
            if (group.contains(MUX) || group.contains("Decoder"))
                for (int bits = 1; bits <= MAX_SELECTOR_BITS; bits++)
                    if (bits != ve.getElementAttributes().get(Keys.SELECTOR_BITS))
                        targets.add(new Target(ve.getElementName(), bits));
        }
        return targets;
    }

    /**
     * Swaps the parts in a copy of the circuit
     *
     * @param target the new type
     * @return null if the target does not fit at all. The wires are null if they can not stay connected.
     */
    private Result swap(Target target) throws Exception {
        VisualElement first = first();
        if (first == null || targets(first).stream().noneMatch(target::matches))
            return null;
        Circuit circuit = doc.getCircuit();
        Result r = new Result();
        ArrayList<VisualElement> elements = new ArrayList<>(circuit.getElements());
        List<Wire> wires = circuit.getWires();
        for (int i : indices) {
            VisualElement old = elements.get(i);
            VisualElement fresh = create(old, target, r.lostSettings);
            if (fresh == null)
                return null;
            findOpenPins(old, fresh, circuit, r);
            findLostNames(old, target.name, r);
            elements.set(i, fresh);
            if (wires != null)
                wires = new SwapLayout(elements, wires, i, old, partners(old, fresh)).findWires();
            r.elements.put(i, fresh);
        }
        r.wires = wires;
        return r;
    }

    private static void findLostNames(VisualElement old, String name, Result r) {
        String label = old.getElementAttributes().getLabel();
        if (label.isEmpty())
            return;
        if (INPUTS.contains(old.getElementName()) && !INPUTS.contains(name))
            r.lostInputs.add(label);
        else if (old.getElementName().equals(OUTPUT))
            r.lostOutputs.add(label);
    }

    /** Creates the new part with all settings that both parts have. Returns null if it can not have the same bit width. */
    private VisualElement create(VisualElement old, Target target, Collection<String> lost) throws Exception {
        VisualElement fresh = doc.createElement(target.name, null);
        ElementAttributes from = old.getElementAttributes();
        ElementAttributes to = fresh.getElementAttributes();
        List<Key> known = doc.getType(fresh).getAttributeList();
        to.set(Keys.ROTATE, from.get(Keys.ROTATE));
        if (known.stream().noneMatch(k -> k.getKey().equals(Keys.BITS.getKey())) && from.getBits() > 1)
            return null;
        for (Key key : doc.getType(old).getAttributeList()) {
            if (!from.contains(key))
                continue;
            if (known.stream().noneMatch(k -> k.getKey().equals(key.getKey()))) {
                // This setting only adds a pin, and pins are reported.
                if (!key.getKey().equals(Keys.WITH_ENABLE.getKey()))
                    lost.add(key.getName());
            } else
                copy(key, from, to);
        }
        // Every part of a generic circuit can have this code, but it is not in the list of its type.
        if (from.contains(Keys.GENERIC))
            to.set(Keys.GENERIC, from.get(Keys.GENERIC));
        if (target.selectorBits > 0)
            to.set(Keys.SELECTOR_BITS, target.selectorBits);
        if (from.contains(Keys.INVERTER_CONFIG) && to.contains(Keys.INVERTER_CONFIG)) {
            InverterConfig.Builder inverted = new InverterConfig.Builder();
            for (PinDescription in : doc.getType(fresh).getInputDescription(to))
                if (from.get(Keys.INVERTER_CONFIG).contains(in.getName()))
                    inverted.add(in.getName());
            to.set(Keys.INVERTER_CONFIG, inverted.build());
        }
        return fresh.setPos(old.getPos());
    }

    @SuppressWarnings("unchecked")
    private static void copy(Key key, ElementAttributes from, ElementAttributes to) {
        to.set(key, from.get(key));
    }

    /** Name of the old pin to name of the new pin. The clock has another name for its only pin. */
    private static Map<String, String> partners(VisualElement old, VisualElement fresh) {
        LinkedHashMap<String, String> partners = new LinkedHashMap<>();
        boolean single = old.getPins().size() == 1 && fresh.getPins().size() == 1;
        for (Pin a : old.getPins())
            for (Pin b : fresh.getPins())
                if (single || (a.getName().equals(b.getName()) && a.getDirection() == b.getDirection()))
                    partners.put(a.getName(), b.getName());
        return partners;
    }

    /** Finds connected pins that get lost, and new inputs that have no wire yet. */
    private void findOpenPins(VisualElement old, VisualElement fresh, Circuit circuit, Result r) {
        Map<String, String> partners = partners(old, fresh);
        for (Pin p : old.getPins()) {
            if (partners.containsKey(p.getName()))
                continue;
            boolean connected = false;
            for (int i = 0; i < circuit.getWires().size(); i++) {
                Wire w = circuit.getWires().get(i);
                if (w.p1.equals(p.getPos()) || w.p2.equals(p.getPos())) {
                    r.looseWires.add(i);
                    connected = true;
                }
            }
            for (VisualElement ve : circuit.getElements())
                connected |= ve != old && ve.isPinPos(p.getPos());
            if (connected)
                r.loosePins.add(p.getName());
        }
        for (Pin p : fresh.getPins())
            if (!partners.containsValue(p.getName()) && p.getDirection() == PinDescription.Direction.input)
                r.openPins.add(p.getName());
    }

    /** The type of the new part. With 0 selector bits it keeps the number of the old part. */
    private static final class Target {
        private final String name;
        private final int selectorBits;

        private Target(String name, int selectorBits) {
            this.name = name;
            this.selectorBits = selectorBits;
        }

        private boolean matches(Target other) {
            return name.equals(other.name) && selectorBits == other.selectorBits;
        }
    }

    private static final class Result {
        private final LinkedHashMap<Integer, VisualElement> elements = new LinkedHashMap<>();
        private List<Wire> wires;
        private final LinkedHashSet<String> loosePins = new LinkedHashSet<>();
        private final TreeSet<Integer> looseWires = new TreeSet<>();
        private final LinkedHashSet<String> openPins = new LinkedHashSet<>();
        private final LinkedHashSet<String> lostSettings = new LinkedHashSet<>();
        private final LinkedHashSet<String> lostInputs = new LinkedHashSet<>();
        private final LinkedHashSet<String> lostOutputs = new LinkedHashSet<>();
    }

    /** The parts keep their place in the list, because it is also the order of the pins of a subcircuit. */
    private static final class Apply implements Modification<Circuit> {
        private final String label;
        private final Result result;

        private Apply(String label, Result result) {
            this.label = label;
            this.result = result;
        }

        @Override
        public void modify(Circuit circuit) {
            for (Map.Entry<Integer, VisualElement> e : result.elements.entrySet())
                circuit.getElements().set(e.getKey(), new VisualElement(e.getValue()));
            ArrayList<Wire> wires = new ArrayList<>();
            for (Wire w : result.wires)
                wires.add(new Wire(new Vector(w.p1), new Vector(w.p2)));
            circuit.getWires().clear();
            circuit.add(wires);
        }

        @Override
        public String toString() {
            return label;
        }
    }
}
