/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.Keys;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.PinException;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.GraphicMinMax;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.model.Net;
import de.neemann.digital.draw.model.NetList;
import de.neemann.digital.draw.shapes.MissingShape;
import de.neemann.digital.gui.components.CircuitComponent;
import de.neemann.digital.undo.Modification;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.ToIntFunction;

import static de.neemann.digital.draw.shapes.GenericShape.SIZE;

/** Compute on a copy. The undo manager replays only the geometry that passed both checks. */
final class TidyLayout implements Modification<Circuit> {
    private final String label;
    private final Circuit layout;

    private TidyLayout(String label, Circuit layout) {
        this.label = label;
        this.layout = layout;
    }

    static TidyLayout plan(Circuit source, ItemSelection selection, String label) throws PinException {
        if (source.getAttributes().get(Keys.LOCKED_MODE))
            throw new PinException("Locked");
        Circuit copy = source.createDeepCopy();
        List<VisualElement> parts = selection.isEmpty() ? copy.getElements() : selection.getElements(copy);
        List<VisualElement> candidates = new ArrayList<>();
        for (VisualElement part : parts)
            if (!Circuit.isHiddenInPresentationMode(part) && part.getPins().size() > 0)
                candidates.add(part);

        Map<Integer, Integer> columns = align(candidates, p -> p.getPos().x);
        Map<Integer, Integer> rows = align(candidates, p -> p.getPos().y);
        Map<Vector, Vector> moves = new HashMap<>();
        for (VisualElement part : candidates) {
            Vector pos = part.getPos();
            Vector target = CircuitComponent.raster(new Vector(columns.get(pos.x), rows.get(pos.y)));
            if (!pos.equals(target)) {
                Vector delta = target.sub(pos);
                for (Pin pin : part.getPins())
                    moves.put(pin.getPos(), pin.getPos().add(delta));
                part.setPos(target);
            }
        }
        Set<Wire> selected = new HashSet<>(selection.getWires(copy));
        Set<Vector> fixedPins = new HashSet<>();
        for (VisualElement part : source.getElements())
            for (Pin pin : part.getPins())
                fixedPins.add(pin.getPos());
        for (Wire w : copy.getWires())
            if (selection.isEmpty() || selected.contains(w)) {
                snapFreeEnd(w.p1, fixedPins, moves);
                snapFreeEnd(w.p2, fixedPins, moves);
            }
        List<Wire> routed = new ArrayList<>();
        Set<Vector> occupied = new HashSet<>();
        for (VisualElement part : copy.getElements())
            for (Pin pin : part.getPins())
                occupied.add(pin.getPos());
        for (Wire w : copy.getWires()) {
            occupied.add(moves.getOrDefault(w.p1, w.p1));
            occupied.add(moves.getOrDefault(w.p2, w.p2));
        }
        boolean changed = !moves.isEmpty();
        for (Wire w : copy.getWires()) {
            Vector a = moves.getOrDefault(w.p1, w.p1);
            Vector b = moves.getOrDefault(w.p2, w.p2);
            boolean attached = moves.containsKey(w.p1) || moves.containsKey(w.p2);
            if (a.equals(b))
                throw new PinException("Collapsed wire");
            if (a.x != b.x && a.y != b.y && (attached || selection.isEmpty() || selected.contains(w))) {
                Vector corner = new Vector(b.x, a.y);
                if (occupied.contains(corner))
                    corner = new Vector(a.x, b.y);
                if (!occupied.add(corner))
                    throw new PinException("Occupied corner");
                routed.add(new Wire(a, corner));
                routed.add(new Wire(corner, b));
                changed = true;
            } else
                routed.add(new Wire(a, b));
        }
        if (!changed)
            return null;
        checkPartSpacing(source, copy);
        // Reject new junctions even on loose wires, before Digital merges straight segments.
        Set<Vector> original = new HashSet<>(fixedPins);
        for (Wire wire : source.getWires()) {
            original.add(wire.p1);
            original.add(wire.p2);
        }
        Set<Vector> destinations = new HashSet<>();
        for (Vector point : original)
            if (!destinations.add(moves.getOrDefault(point, point)))
                throw new PinException("Joined endpoints");
        checkPoints(occupied, routed);
        copy.getWires().clear();
        copy.getWires().addAll(routed);
        copy.elementsMoved();
        Set<Vector> pins = new HashSet<>();
        for (VisualElement part : copy.getElements())
            for (Pin pin : part.getPins())
                pins.add(pin.getPos());
        checkPoints(pins, copy.getWires());
        if (!connections(source).equals(connections(copy)))
            throw new PinException("Connections changed");
        return new TidyLayout(label, copy);
    }

    private static void snapFreeEnd(Vector point, Set<Vector> pins, Map<Vector, Vector> moves) {
        Vector snapped = CircuitComponent.raster(point);
        if (!point.equals(snapped) && !pins.contains(point))
            moves.put(point, snapped);
    }

    private static void checkPartSpacing(Circuit source, Circuit copy) throws PinException {
        for (int i = 0; i < copy.getElements().size(); i++) {
            VisualElement moved = copy.getElements().get(i);
            if (moved.getPos().equals(source.getElements().get(i).getPos()))
                continue;
            GraphicMinMax a = moved.getMinMax(false);
            for (VisualElement other : copy.getElements()) {
                if (moved == other || Circuit.isHiddenInPresentationMode(other))
                    continue;
                GraphicMinMax b = other.getMinMax(false);
                if (a.getMin().x < b.getMax().x && b.getMin().x < a.getMax().x
                        && a.getMin().y < b.getMax().y && b.getMin().y < a.getMax().y)
                    throw new PinException("Parts overlap");
            }
        }
    }

    // Keep established rows. Only pull an isolated coordinate one grid step toward a neighbour.
    private static Map<Integer, Integer> align(List<VisualElement> parts, ToIntFunction<VisualElement> axis) {
        Map<Integer, Integer> counts = new HashMap<>();
        for (VisualElement part : parts)
            counts.merge(axis.applyAsInt(part), 1, Integer::sum);
        Map<Integer, Integer> targets = new HashMap<>();
        for (int p : new TreeSet<>(counts.keySet())) {
            int target = p;
            if (counts.get(p) == 1) {
                if (counts.getOrDefault(p + SIZE, 0) > 1)
                    target = p + SIZE;
                else if (targets.getOrDefault(p - SIZE, p) == p - SIZE)
                    target = p - SIZE;
            }
            targets.put(p, target);
        }
        return targets;
    }

    /** Pin ordinals are stable because tidy never changes parts, pin order or attributes. */
    static List<Integer> connections(Circuit circuit) throws PinException {
        NetList nets = new NetList(circuit);
        List<Pin> pins = new ArrayList<>();
        for (VisualElement part : circuit.getElements()) {
            if (part.getShape() instanceof MissingShape)
                throw new PinException("Missing part");
            for (Pin pin : part.getPins()) {
                nets.add(pin);
                pins.add(pin);
            }
        }
        Map<Net, Integer> first = new IdentityHashMap<>();
        List<Integer> groups = new ArrayList<>();
        for (Pin pin : pins) {
            Net net = nets.getNetOfPin(pin);
            first.putIfAbsent(net, groups.size());
            groups.add(net == null ? -1 : first.get(net));
        }
        // Include loose wire nets. Joining one to an existing net must also fail.
        groups.add(nets.size());
        return groups;
    }

    private static void checkPoints(Set<Vector> pins, List<Wire> wires) throws PinException {
        Map<Integer, TreeSet<Integer>> rows = new HashMap<>();
        Map<Integer, TreeSet<Integer>> columns = new HashMap<>();
        for (Vector p : pins) {
            rows.computeIfAbsent(p.y, k -> new TreeSet<>()).add(p.x);
            columns.computeIfAbsent(p.x, k -> new TreeSet<>()).add(p.y);
        }
        for (Wire wire : wires) {
            Vector a = wire.p1;
            Vector b = wire.p2;
            if (a.x == b.x)
                checkSpan(columns.get(a.x), a.y, b.y);
            else if (a.y == b.y)
                checkSpan(rows.get(a.y), a.x, b.x);
            else
                for (Vector pin : pins)
                    if (!a.equals(pin) && !b.equals(pin) && wire.contains(pin, 1))
                        throw new PinException("Wire crosses pin");
        }
    }

    private static void checkSpan(TreeSet<Integer> pins, int a, int b) throws PinException {
        if (pins == null)
            return;
        Integer next = pins.higher(Math.min(a, b));
        if (next != null && next < Math.max(a, b))
            throw new PinException("Wire crosses pin");
    }

    @Override
    public void modify(Circuit circuit) {
        for (int i = 0; i < layout.getElements().size(); i++)
            circuit.getElements().get(i).setPos(layout.getElements().get(i).getPos());
        circuit.getWires().clear();
        for (Wire wire : layout.getWires())
            circuit.getWires().add(new Wire(wire));
        circuit.elementsMoved();
    }

    @Override
    public String toString() {
        return label;
    }
}
