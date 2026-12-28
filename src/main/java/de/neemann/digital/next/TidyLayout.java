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
        Set<VisualElement> selectedParts = new HashSet<>(selection.getElements(copy));
        Set<Wire> selectedWires = new HashSet<>(selection.getWires(copy));
        Map<Vector, List<Wire>> links = new HashMap<>();
        for (Wire w : copy.getWires()) {
            links.computeIfAbsent(w.p1, k -> new ArrayList<>()).add(w);
            links.computeIfAbsent(w.p2, k -> new ArrayList<>()).add(w);
        }
        Map<Vector, List<VisualElement>> pins = new HashMap<>();
        for (VisualElement part : copy.getElements())
            for (Pin pin : part.getPins())
                pins.computeIfAbsent(pin.getPos(), k -> new ArrayList<>()).add(part);

        // Only shorten unbranched paths. Never re-route the straight wires of a neighbouring gate.
        Set<Wire> visited = new HashSet<>();
        boolean changed = false;
        for (VisualElement part : copy.getElements()) {
            for (Pin pin : part.getPins()) {
                Vector start = pin.getPos();
                List<Wire> adjacent = links.get(start);
                if (adjacent == null || adjacent.size() != 1)
                    continue;
                List<Wire> path = new ArrayList<>();
                Vector end = start;
                Wire next = adjacent.get(0);
                while (visited.add(next)) {
                    path.add(next);
                    end = end.equals(next.p1) ? next.p2 : next.p1;
                    List<Wire> pair = links.get(end);
                    if (pins.containsKey(end) || pair.size() != 2)
                        break;
                    next = pair.get(0) == next ? pair.get(1) : pair.get(0);
                }
                if (path.isEmpty() || start.equals(end) || !pins.containsKey(end) || links.get(end).size() != 1)
                    continue;
                VisualElement other = pins.get(end).get(0);
                boolean moveStart = selection.isEmpty() || selectedParts.contains(part);
                boolean moveEnd = selection.isEmpty() || selectedParts.contains(other);
                if (!moveStart && !moveEnd && !selectedWires.containsAll(path))
                    continue;
                if (start.x == end.x || start.y == end.y) {
                    if (path.size() == 1 || !clear(copy, path, start, end, null))
                        continue;
                } else if (moveEnd && movable(pins, end) && straighten(copy, path, start, end, other)) {
                    end = other.getPins().get(0).getPos();
                } else if (moveStart && movable(pins, start) && straighten(copy, path, end, start, part)) {
                    start = part.getPins().get(0).getPos();
                } else
                    continue;
                copy.getWires().removeAll(new HashSet<>(path));
                copy.getWires().add(new Wire(start, end));
                changed = true;
            }
        }
        if (!changed)
            return null;
        copy.elementsMoved();
        if (!improves(source, copy))
            return null;
        if (!connections(source).equals(connections(copy)))
            throw new PinException("Connections changed");
        return new TidyLayout(label, copy);
    }

    private static boolean movable(Map<Vector, List<VisualElement>> pins, Vector point) {
        List<VisualElement> parts = pins.get(point);
        return parts.size() == 1 && parts.get(0).getPins().size() == 1;
    }

    private static boolean straighten(Circuit circuit, List<Wire> path, Vector fixed, Vector end, VisualElement part) {
        Vector delta = fixed.sub(end);
        boolean horizontal = Math.abs(delta.x) > Math.abs(delta.y);
        Vector shift = horizontal ? new Vector(0, delta.y) : new Vector(delta.x, 0);
        if (Math.abs((long) shift.x) + Math.abs((long) shift.y) > 2 * SIZE)
            return false;
        Vector old = part.getPos();
        Vector target = CircuitComponent.raster(old.add(shift));
        Vector dest = end.add(target.sub(old));
        if (Math.hypot((double) dest.x - fixed.x, (double) dest.y - fixed.y)
                > Math.hypot((double) end.x - fixed.x, (double) end.y - fixed.y))
            return false;
        if (dest.equals(fixed) || (horizontal ? dest.y != fixed.y : dest.x != fixed.x))
            return false;
        part.setPos(target);
        if (clear(circuit, path, fixed, dest, part))
            return true;
        part.setPos(old);
        return false;
    }

    // Leave the path alone if the shortcut or the moved body touches another part or wire endpoint.
    private static boolean clear(Circuit circuit, List<Wire> path, Vector a, Vector b, VisualElement moved) {
        Wire direct = new Wire(a, b);
        GraphicMinMax box = moved == null ? null : moved.getMinMax(false);
        for (VisualElement part : circuit.getElements()) {
            for (Pin pin : part.getPins()) {
                Vector p = pin.getPos();
                if (!p.equals(a) && !p.equals(b) && direct.isPosOnWire(p))
                    return false;
            }
            if (Circuit.isHiddenInPresentationMode(part))
                continue;
            GraphicMinMax bounds = part.getMinMax(false);
            if (box != null && part != moved && intersects(bounds, box.getMin(), box.getMax()))
                return false;
            if (intersects(bounds, a, b)) {
                boolean endpoint = false;
                for (Pin pin : part.getPins())
                    if (pin.getPos().equals(a) || pin.getPos().equals(b))
                        endpoint = true;
                if (!endpoint || intersects(bounds, inset(a, b), inset(b, a)))
                    return false;
            }
        }
        for (Wire w : circuit.getWires()) {
            if (path.contains(w))
                continue;
            if (direct.contains(w.p1, 1) || direct.contains(w.p2, 1)
                    || box != null && intersects(box, w.p1, w.p2))
                return false;
        }
        return true;
    }

    // Ignore only the pin marker at the two ends.
    private static Vector inset(Vector a, Vector b) {
        return a.add(Integer.compare(b.x, a.x) * 6, Integer.compare(b.y, a.y) * 6);
    }

    private static boolean intersects(GraphicMinMax box, Vector a, Vector b) {
        return Math.min(a.x, b.x) <= box.getMax().x && Math.max(a.x, b.x) >= box.getMin().x
                && Math.min(a.y, b.y) <= box.getMax().y && Math.max(a.y, b.y) >= box.getMin().y;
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

    // A replacement is one straight segment. It cannot add bends at its two unbranched terminals.
    private static boolean improves(Circuit before, Circuit after) {
        int segments = before.getWires().size() - after.getWires().size();
        int diagonals = 0;
        double length = 0;
        for (Wire w : before.getWires()) {
            if (w.p1.x != w.p2.x && w.p1.y != w.p2.y) diagonals++;
            length += Math.hypot((double) w.p1.x - w.p2.x, (double) w.p1.y - w.p2.y);
        }
        for (Wire w : after.getWires()) {
            if (w.p1.x != w.p2.x && w.p1.y != w.p2.y) diagonals--;
            length -= Math.hypot((double) w.p1.x - w.p2.x, (double) w.p1.y - w.p2.y);
        }
        return segments >= 0 && diagonals >= 0 && length >= -1e-6 && (segments > 0 || diagonals > 0);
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
