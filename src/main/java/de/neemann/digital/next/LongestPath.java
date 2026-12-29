/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.BitsException;
import de.neemann.digital.core.Model;
import de.neemann.digital.core.Node;
import de.neemann.digital.core.NodeException;
import de.neemann.digital.core.NodeInterface;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.ObservableValues;
import de.neemann.digital.core.Observer;
import de.neemann.digital.core.element.Key;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.element.PinDescriptions;
import de.neemann.digital.core.io.Out;
import de.neemann.digital.core.memory.Counter;
import de.neemann.digital.core.memory.CounterPreset;
import de.neemann.digital.core.memory.RAMInterface;
import de.neemann.digital.core.switching.PlainSwitch;
import de.neemann.digital.core.wiring.Splitter;
import de.neemann.digital.core.wiring.bus.CommonBusValue;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.PinException;
import de.neemann.digital.draw.elements.Tunnel;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.library.ElementLibrary;
import de.neemann.digital.draw.library.ElementNotFoundException;
import de.neemann.digital.draw.model.ModelCreator;
import de.neemann.digital.draw.model.ModelEntry;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Finds the way with the most gates between two places that keep or supply a value:
 * inputs, outputs, flip-flops, registers and memories.
 * A gate is a part that takes one step in the simulation. Splitters and wires take none.
 */
final class LongestPath {
    /** One signal goes through one part. */
    private static final class Edge {
        private final Signal from;
        private final Signal to;
        private final NodeInterface node;
        /** Bundles between the two signals. They are only for the marks. */
        private final Set<ObservableValue> via = Collections.newSetFromMap(new IdentityHashMap<>());

        private Edge(Signal from, Signal to, NodeInterface node) {
            this.from = from;
            this.to = to;
            this.node = node;
        }

        private int gates() {
            return node instanceof Node ? 1 : 0;
        }
    }

    /** A net, or several nets that switches connect. */
    private static final class Signal {
        private final List<ObservableValue> values = new ArrayList<>();
        private final List<Edge> next = new ArrayList<>();
        private final List<Edge> before = new ArrayList<>();
        private ModelEntry driver;
        private int open;
        /** Gates up to this signal, -1 if only constants reach it. */
        private int gates = -1;
        private int parts;
        private Edge best;

        private boolean isStart() {
            return driver != null && !values.get(0).isConstant() && (before.isEmpty() || hasState(driver.getElement()));
        }
    }

    private final ElementLibrary library;
    private final Circuit circuit;
    private final Circuit shown;
    /** All signal values in the order of the circuit, so that the same circuit always gives the same path. */
    private final List<ObservableValue> values = new ArrayList<>();
    private final Map<ObservableValue, Signal> signals = new IdentityHashMap<>();
    private final Map<ObservableValue, List<ModelEntry>> readers = new IdentityHashMap<>();
    private final Map<Object, ModelEntry> owners = new IdentityHashMap<>();
    private final Set<Integer> elements = new TreeSet<>();
    private final Set<Integer> wires = new TreeSet<>();
    private final JSONArray steps = new JSONArray();

    static void register(Sidecar sidecar, HashMap<String, Sidecar.Handler> handlers) {
        handlers.put("analyse.longestPath", p -> {
            DocumentSession d = sidecar.doc(p);
            // The model leaves its values in the wires. The document must not see them.
            return new LongestPath(d.getCircuit().createDeepCopy(), d.getLibrary()).search();
        });
    }

    private LongestPath(Circuit shown, ElementLibrary library) throws NodeException, ElementNotFoundException {
        this.library = library;
        this.shown = shown;
        circuit = ModelCreator.fixGenerics(shown, library);
    }

    private JSONObject search() throws PinException, NodeException, ElementNotFoundException {
        ModelCreator creator = new ModelCreator(circuit, library, false);
        Model model = creator.createModel(true);
        try {
            collect(creator);
            List<Signal> order = sort();
            JSONObject result = new JSONObject();
            if (order.size() < all().size()) {
                showLoop(new HashSet<>(order));
                result.put("loop", true);
            } else
                showPath(longest(order), result);
            return result.put("steps", steps).put("elements", elements).put("wires", wires);
        } finally {
            model.close();
        }
    }

    private void collect(ModelCreator creator) throws PinException, NodeException, ElementNotFoundException {
        for (ModelEntry entry : creator) {
            owners.put(entry.getElement(), entry);
            for (ObservableValue in : entry.getIoState().getInputs())
                if (in != null) {
                    readers.computeIfAbsent(in, k -> new ArrayList<>()).add(entry);
                    signal(in);
                }
            for (ObservableValue out : entry.getIoState().getOutputs())
                signal(out).driver = entry;
        }
        for (int i = 0; i < values.size(); i++)
            for (Observer o : values.get(i).getObservers())
                if (o instanceof PlainSwitch)
                    connect(values.get(i), (PlainSwitch) o);
                else if (o instanceof NodeInterface && !hasState(o))
                    for (ObservableValue out : ((NodeInterface) o).getOutputs())
                        signal(out);
        for (ObservableValue from : values)
            for (Observer o : from.getObservers())
                if (o instanceof NodeInterface && !hasState(o) && !(o instanceof PlainSwitch))
                    for (ObservableValue out : ((NodeInterface) o).getOutputs())
                        if (!isSupply(out) && !drives(out, from))
                            addEdges(from, out, (NodeInterface) o);
        for (ModelEntry entry : creator)
            passThrough(entry);
    }

    /** A memory shows the addressed word at once, and the overflow of a counter follows its enable. Both do not wait for the clock. */
    private void passThrough(ModelEntry entry) throws PinException, ElementNotFoundException, NodeException {
        boolean counter = entry.getElement() instanceof Counter || entry.getElement() instanceof CounterPreset;
        if (!hasState(entry.getElement()) || !(counter || entry.getElement() instanceof RAMInterface))
            return;
        VisualElement ve = entry.getVisualElement();
        PinDescriptions pins = library.getElementType(ve.getElementName(), ve.getElementAttributes()).getInputDescription(ve.getElementAttributes());
        List<ObservableValue> ins = entry.getIoState().getInputs();
        ObservableValues outs = entry.getIoState().getOutputs();
        for (int i = 0; i < pins.size(); i++) {
            ObservableValue in = ins.get(i);
            // The part listens only to the inputs that can change an output.
            if (in == null || pins.get(i).isClock() || !in.getObservers().contains(entry.getElement()))
                continue;
            for (ObservableValue out : counter ? Collections.singletonList(outs.get(1)) : outs)
                if (!isSupply(out) && !drives(out, in))
                    addEdge(new Edge(signals.get(in), signals.get(out), (NodeInterface) entry.getElement()));
        }
    }

    /** A bundle carries several signals. A splitter gives back only its own bits, so the others do not reach it. */
    private void addEdges(ObservableValue from, ObservableValue out, NodeInterface node) throws BitsException {
        Edge direct = new Edge(signals.get(from), signals.get(out), node);
        ModelEntry owner = signals.get(out).driver;
        if (!(node instanceof Node) && isSplitter(owner) && isSplitter(signals.get(from).driver)) {
            int i = indexOf(owner.getIoState().getInputs(), from);
            int o = indexOf(owner.getIoState().getOutputs(), out);
            if (i >= 0 && o >= 0) {
                Splitter.Port in = ports(owner, Keys.INPUT_SPLIT).getPort(i);
                Splitter.Port p = ports(owner, Keys.OUTPUT_SPLIT).getPort(o);
                int low = Math.max(0, p.getPos() - in.getPos());
                addSources(from, low, Math.min(in.getBits(), p.getPos() + p.getBits() - in.getPos()), direct, new ArrayList<>());
                return;
            }
        }
        addEdge(direct);
    }

    private void addSources(ObservableValue bundle, int low, int high, Edge direct, List<ObservableValue> via) throws BitsException {
        ModelEntry join = signals.get(bundle).driver;
        int o = isSplitter(join) ? indexOf(join.getIoState().getOutputs(), bundle) : -1;
        if (o < 0) {
            Edge e = new Edge(signals.get(bundle), direct.to, direct.node);
            e.via.addAll(via);
            addEdge(e);
            return;
        }
        List<ObservableValue> next = new ArrayList<>(via);
        next.add(bundle);
        int start = ports(join, Keys.OUTPUT_SPLIT).getPort(o).getPos();
        int i = 0;
        for (Splitter.Port in : ports(join, Keys.INPUT_SPLIT)) {
            int from = Math.max(0, start + low - in.getPos());
            int to = Math.min(in.getBits(), start + high - in.getPos());
            if (from < to)
                addSources(join.getIoState().getInputs().get(i), from, to, direct, next);
            i++;
        }
    }

    private static boolean isSplitter(ModelEntry entry) {
        return entry != null && entry.getElement() instanceof Splitter;
    }

    private static Splitter.Ports ports(ModelEntry splitter, Key<String> key) throws BitsException {
        return new Splitter.Ports(splitter.getVisualElement().getElementAttributes().get(key));
    }

    private static int indexOf(List<ObservableValue> values, ObservableValue value) {
        for (int i = 0; i < values.size(); i++)
            if (values.get(i) == value)
                return i;
        return -1;
    }

    private static boolean hasState(Object node) {
        return node instanceof Node && ((Node) node).hasState();
    }

    /** No part can change a net that is connected to a constant. */
    private static boolean isSupply(ObservableValue value) {
        return value instanceof CommonBusValue && ((CommonBusValue) value).searchConstant() != null;
    }

    /** A two-way pin reads the net that it drives. This is no loop. */
    private static boolean drives(ObservableValue out, ObservableValue net) {
        if (out == net)
            return true;
        if (net instanceof CommonBusValue)
            for (ObservableValue in : ((CommonBusValue) net).getInputs())
                if (in == out)
                    return true;
        return false;
    }

    /** The signal can go through a switch in both directions. So both sides are one net. */
    private void connect(ObservableValue net, PlainSwitch s) {
        if (isSupply(net) || net.isConstant())
            return;
        for (ObservableValue out : s.getOutputs()) {
            signal(out);
            for (Observer o : out.getObservers())
                if (o instanceof CommonBusValue && o != net && !isSupply((CommonBusValue) o))
                    join(signal(net), signal((CommonBusValue) o));
        }
    }

    private void join(Signal a, Signal b) {
        if (a == b)
            return;
        a.values.addAll(b.values);
        if (a.driver == null)
            a.driver = b.driver;
        for (ObservableValue v : b.values)
            signals.put(v, a);
    }

    private static void addEdge(Edge e) {
        if (e.from == e.to && e.gates() == 0)
            return;
        e.from.next.add(e);
        e.to.before.add(e);
        e.to.open++;
    }

    private Signal signal(ObservableValue value) {
        return signals.computeIfAbsent(value, v -> {
            Signal s = new Signal();
            s.values.add(v);
            values.add(v);
            return s;
        });
    }

    private Set<Signal> all() {
        Set<Signal> all = new LinkedHashSet<>();
        for (ObservableValue v : values)
            all.add(signals.get(v));
        return all;
    }

    /** Signals in the order of the data flow. Signals in and after a loop are missing. */
    private List<Signal> sort() {
        List<Signal> order = new ArrayList<>();
        for (Signal s : all())
            if (s.open == 0)
                order.add(s);
        for (int i = 0; i < order.size(); i++)
            for (Edge e : order.get(i).next)
                if (--e.to.open == 0)
                    order.add(e.to);
        return order;
    }

    private Signal longest(List<Signal> order) {
        Signal last = null;
        boolean lastIsRead = false;
        for (Signal s : order) {
            if (s.gates < 0 && s.isStart())
                s.gates = 0;
            if (s.gates < 0)
                continue;
            for (Edge e : s.next) {
                int gates = s.gates + e.gates();
                if (gates > e.to.gates || (gates == e.to.gates && s.parts + 1 > e.to.parts)) {
                    e.to.gates = gates;
                    e.to.parts = s.parts + 1;
                    e.to.best = e;
                }
            }
            // An output that nobody reads counts only if there is no other end.
            boolean isRead = end(s) != null;
            if (last == null || (isRead && !lastIsRead) || (isRead == lastIsRead
                    && (s.gates > last.gates || (s.gates == last.gates && s.parts > last.parts)))) {
                last = s;
                lastIsRead = isRead;
            }
        }
        return last;
    }

    private void showPath(Signal last, JSONObject result) {
        result.put("gates", last == null ? 0 : last.gates);
        if (last == null || last.gates == 0)
            return;
        ArrayDeque<Edge> path = new ArrayDeque<>();
        Signal first = last;
        while (first.best != null) {
            path.addFirst(first.best);
            first = first.best.from;
        }
        VisualElement start = first.driver.getContainingVisualElement();
        put(result, "start", start);
        Way way = new Way(start);
        for (Edge e : path)
            way.follow(e);
        ModelEntry end = end(last);
        if (end != null) {
            way.reach(end.getContainingVisualElement(), last);
            put(result, "end", end.getContainingVisualElement());
        }
    }

    /** The part that takes the signal and passes nothing on in the same step. */
    private ModelEntry end(Signal s) {
        ModelEntry found = null;
        for (ObservableValue v : s.values)
            for (ModelEntry e : readers.getOrDefault(v, Collections.emptyList())) {
                if (e.getElement() instanceof Out)
                    return e;
                if (hasState(e.getElement()) || (found == null && e.getIoState().outputCount() == 0))
                    found = e;
            }
        return found;
    }

    private void showLoop(Set<Signal> sorted) {
        Signal s = null;
        for (Signal i : all())
            if (!sorted.contains(i)) {
                s = i;
                break;
            }
        // Each signal that is left has a signal before it that is left too. So the way back ends in the loop.
        Set<Signal> seen = new HashSet<>();
        while (seen.add(s))
            for (Edge e : s.before)
                if (!sorted.contains(e.from)) {
                    s = e.from;
                    break;
                }
        List<Edge> loop = shortestLoop(s);
        int first = 0;
        while (first < loop.size() - 1 && owner(loop.get(first)) == null)
            first++;
        ModelEntry owner = owner(loop.get(first));
        if (owner == null)
            return;
        Way way = new Way(owner.getContainingVisualElement());
        for (int i = 1; i <= loop.size(); i++)
            way.follow(loop.get((first + i) % loop.size()), i == 1 ? loop.get(first).to : null);
    }

    private static List<Edge> shortestLoop(Signal s) {
        Map<Signal, Edge> reachedBy = new HashMap<>();
        ArrayDeque<Signal> queue = new ArrayDeque<>();
        queue.add(s);
        while (!reachedBy.containsKey(s))
            for (Edge e : queue.remove().next)
                if (reachedBy.putIfAbsent(e.to, e) == null)
                    queue.add(e.to);
        ArrayDeque<Edge> loop = new ArrayDeque<>();
        Signal i = s;
        do {
            Edge e = reachedBy.get(i);
            loop.addFirst(e);
            i = e.from;
        } while (i != s);
        return new ArrayList<>(loop);
    }

    private ModelEntry owner(Edge e) {
        ModelEntry owner = owners.get(e.node);
        return owner != null ? owner : e.to.driver;
    }

    private void put(JSONObject o, String key, VisualElement ve) {
        o.put(key, name(ve));
    }

    private String name(VisualElement ve) {
        String label = ve.getElementAttributes().getLabel().replace('\n', ' ').trim();
        if (!label.isEmpty())
            return label;
        try {
            return library.getElementType(ve.getElementName(), ve.getElementAttributes()).getTranslatedName().replaceFirst("\\.dig$", "");
        } catch (ElementNotFoundException e) {
            return ve.getElementName();
        }
    }

    /** Collects the parts and wires that the signal passes in the shown circuit. */
    private final class Way {
        private VisualElement at;
        private final Set<ObservableValue> net = Collections.newSetFromMap(new IdentityHashMap<>());
        private int gates;

        private Way(VisualElement start) {
            at = start;
            mark(start);
        }

        private void follow(Edge e) {
            follow(e, null);
        }

        private void follow(Edge e, Signal start) {
            if (start != null)
                net.addAll(start.values);
            net.addAll(e.from.values);
            net.addAll(e.via);
            ModelEntry owner = owner(e);
            if (owner != null) {
                VisualElement part = owner.getContainingVisualElement();
                reach(part, null);
                if (e.gates() > 0)
                    count(part);
            } else
                gates += e.gates();
        }

        private void count(VisualElement part) {
            gates++;
            JSONObject step = steps.length() == 0 ? null : steps.getJSONObject(steps.length() - 1);
            int index = index(part);
            if (step == null || step.getInt("element") != index) {
                step = new JSONObject().put("element", index).put("name", name(part)).put("from", gates);
                steps.put(step);
            }
            step.put("to", gates);
        }

        private void reach(VisualElement part, Signal last) {
            if (last != null)
                net.addAll(last.values);
            if (part != at)
                route(at, part);
            at = part;
            mark(part);
            net.clear();
        }

        /** Marks only the wires between the two parts, not the other branches of the net. */
        private void route(VisualElement from, VisualElement to) {
            Map<Vector, List<Integer>> ends = new HashMap<>();
            List<Integer> all = new ArrayList<>();
            for (int i = 0; i < circuit.getWires().size(); i++) {
                Wire w = circuit.getWires().get(i);
                if (w.getValue() != null && net.contains(w.getValue())) {
                    all.add(i);
                    ends.computeIfAbsent(w.p1, k -> new ArrayList<>()).add(i);
                    ends.computeIfAbsent(w.p2, k -> new ArrayList<>()).add(i);
                }
            }
            Map<Vector, List<Vector>> tunnels = tunnels(ends.keySet());
            Map<Vector, Vector> before = new HashMap<>();
            ArrayDeque<Vector> queue = new ArrayDeque<>();
            for (Pin p : from.getPins())
                if (p.getDirection() != Pin.Direction.input) {
                    before.put(p.getPos(), null);
                    queue.add(p.getPos());
                }
            Set<Vector> goals = new HashSet<>();
            for (Pin p : to.getPins())
                if (p.getDirection() != Pin.Direction.output)
                    goals.add(p.getPos());
            while (!queue.isEmpty()) {
                Vector pos = queue.remove();
                if (goals.contains(pos)) {
                    markWay(pos, before, ends);
                    return;
                }
                for (int i : ends.getOrDefault(pos, Collections.emptyList())) {
                    Wire w = circuit.getWires().get(i);
                    Vector other = w.p1.equals(pos) ? w.p2 : w.p1;
                    if (!before.containsKey(other)) {
                        before.put(other, pos);
                        queue.add(other);
                    }
                }
                for (Vector other : tunnels.getOrDefault(pos, Collections.emptyList()))
                    if (!before.containsKey(other)) {
                        before.put(other, pos);
                        queue.add(other);
                    }
            }
            // The signal goes through a subcircuit that has no gate in it.
            for (int i : all)
                markWire(i);
        }

        private void markWay(Vector end, Map<Vector, Vector> before, Map<Vector, List<Integer>> ends) {
            for (Vector pos = end; before.get(pos) != null; pos = before.get(pos))
                for (int i : ends.getOrDefault(pos, Collections.emptyList())) {
                    Wire w = circuit.getWires().get(i);
                    if ((w.p1.equals(pos) ? w.p2 : w.p1).equals(before.get(pos)))
                        markWire(i);
                }
        }

        /** Tunnels with the same name connect their places. */
        private Map<Vector, List<Vector>> tunnels(Set<Vector> places) {
            Map<String, List<Vector>> names = new HashMap<>();
            Map<Vector, List<Vector>> jumps = new HashMap<>();
            for (VisualElement ve : circuit.getElements())
                if (ve.equalsDescription(Tunnel.DESCRIPTION) && places.contains(ve.getPos())) {
                    List<Vector> same = names.computeIfAbsent(ve.getElementAttributes().get(Keys.NETNAME).trim(), k -> new ArrayList<>());
                    same.add(ve.getPos());
                    jumps.put(ve.getPos(), same);
                }
            return jumps;
        }
    }

    private void mark(VisualElement part) {
        int i = index(part);
        if (i >= 0)
            elements.add(i);
    }

    /** A generic circuit is resolved to a new circuit that can have other parts at other indices. */
    private int index(VisualElement part) {
        for (int i = 0; i < shown.getElements().size(); i++) {
            VisualElement ve = shown.getElements().get(i);
            if (ve == part || (shown != circuit && ve.getPos().equals(part.getPos()) && ve.getElementName().equals(part.getElementName())))
                return i;
        }
        return -1;
    }

    private void markWire(int index) {
        Wire w = circuit.getWires().get(index);
        for (int i = 0; i < shown.getWires().size(); i++) {
            Wire s = shown.getWires().get(i);
            if (s == w || (shown != circuit && s.p1.equals(w.p1) && s.p2.equals(w.p2)))
                wires.add(i);
        }
    }
}
