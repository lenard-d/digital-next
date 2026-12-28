/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.Tunnel;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.elements.WireConsistencyChecker;
import de.neemann.digital.draw.graphics.GraphicMinMax;
import de.neemann.digital.draw.graphics.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static de.neemann.digital.draw.shapes.GenericShape.SIZE;

/**
 * Finds the place of a swapped part and moves the wire ends to its pins. It tries simple layouts and keeps
 * only those where each pin has exactly the same connections as before.
 */
final class SwapLayout {
    /** A connector goes around at most this many grid steps away from the part. */
    private static final int MAX_DETOUR = 4;
    private static final int BEND_COST = 30;
    private static final int OVERLAP_COST = 1000;

    private final List<VisualElement> elements;
    private final List<Wire> before;
    private final VisualElement part;
    private final Vector start;
    /** Positions of the old pins, the pins of the new part belong to {@link #start}. */
    private final List<Vector> oldPins = new ArrayList<>();
    private final List<Vector> newPins = new ArrayList<>();
    /** Ends of wires that become loose, and new pins without a partner. */
    private final List<Vector> looseEnds = new ArrayList<>();
    private final List<Vector> unusedPins = new ArrayList<>();
    /** Positions of the pins of all other parts. */
    private final List<Vector> others = new ArrayList<>();
    private final HashSet<Vector> tunnels = new HashSet<>();
    private final Nets netsBefore;

    private Vector shift;
    private int cost;

    /**
     * Creates a new instance
     *
     * @param elements the parts, with the new part at its index
     * @param wires    the wires before the swap
     * @param index    the index of the part
     * @param old      the old part
     * @param partners the names of the pins that stay connected, old to new
     */
    SwapLayout(List<VisualElement> elements, List<Wire> wires, int index, VisualElement old, Map<String, String> partners) {
        this.elements = elements;
        before = wires;
        part = elements.get(index);
        start = part.getPos();
        netsBefore = new Nets(wires);
        for (int i = 0; i < elements.size(); i++)
            if (i != index)
                for (Pin p : elements.get(i).getPins()) {
                    others.add(p.getPos());
                    if (elements.get(i).equalsDescription(Tunnel.DESCRIPTION))
                        tunnels.add(p.getPos());
                }
        for (Pin p : old.getPins())
            if (partners.containsKey(p.getName())) {
                oldPins.add(p.getPos());
                newPins.add(position(partners.get(p.getName())));
            } else if (netsBefore.hasWire(p.getPos()))
                looseEnds.add(p.getPos());
        for (Pin p : part.getPins())
            if (!partners.containsValue(p.getName()))
                unusedPins.add(p.getPos());
    }

    private Vector position(String pinName) {
        for (Pin p : part.getPins())
            if (p.getName().equals(pinName))
                return p.getPos();
        throw new IllegalArgumentException(pinName);
    }

    /**
     * Moves the new part to the best place
     *
     * @return the new wires, or null if no simple layout keeps the connections
     */
    List<Wire> findWires() {
        LinkedHashSet<Vector> shifts = new LinkedHashSet<>();
        shifts.add(new Vector(0, 0));
        for (int i = 0; i < oldPins.size(); i++)
            if (isConnected(oldPins.get(i)))
                shifts.add(oldPins.get(i).sub(newPins.get(i)));
        List<Wire> best = tryPlaces(shifts);
        if (best == null) {
            // A step to the side can move the pins away from a wire that passes there.
            LinkedHashSet<Vector> more = new LinkedHashSet<>();
            for (int i = 1; i <= MAX_DETOUR; i++)
                for (Vector s : shifts)
                    for (Vector step : new Vector[]{new Vector(1, 0), new Vector(-1, 0), new Vector(0, 1), new Vector(0, -1)})
                        more.add(s.add(step.mul(SIZE * i)));
            best = tryPlaces(more);
        }
        return best;
    }

    private List<Wire> tryPlaces(LinkedHashSet<Vector> shifts) {
        List<Wire> best = null;
        Vector bestShift = null;
        int bestCost = Integer.MAX_VALUE;
        for (Vector s : shifts) {
            shift = s;
            part.setPos(start.add(s));
            int place = (s.x == 0 && s.y == 0 ? 0 : 1) + OVERLAP_COST * countOverlaps();
            for (boolean reverse : new boolean[]{false, true}) {
                cost = place;
                List<Wire> wires = connect(reverse);
                if (wires != null && cost < bestCost) {
                    best = wires;
                    bestShift = s;
                    bestCost = cost;
                }
            }
        }
        part.setPos(bestShift == null ? start : start.add(bestShift));
        return best;
    }

    private boolean isConnected(Vector pin) {
        return netsBefore.hasWire(pin) || others.contains(pin);
    }

    private int countOverlaps() {
        GraphicMinMax a = part.getMinMax(false);
        int count = 0;
        for (VisualElement ve : elements)
            if (ve != part) {
                GraphicMinMax b = ve.getMinMax(false);
                if (a.getMin().x < b.getMax().x && b.getMin().x < a.getMax().x && a.getMin().y < b.getMax().y && b.getMin().y < a.getMax().y)
                    count++;
            }
        return count;
    }

    private List<Wire> connect(boolean reverse) {
        List<Vector> pins = pinPositions();
        List<Wire> wires = shortenLooseWires(pins);
        if (wires == null)
            return null;
        ArrayList<Integer> order = new ArrayList<>();
        for (int i = 0; i < oldPins.size(); i++)
            if (isConnected(oldPins.get(i)) && !oldPins.get(i).equals(target(i)))
                order.add(i);
        if (reverse)
            Collections.reverse(order);
        boolean[] moved = new boolean[oldPins.size()];
        for (int i : order) {
            moved[i] = true;
            Option best = null;
            for (Option o : options(oldPins.get(i), target(i), wires))
                if ((best == null || o.cost < best.cost) && isCorrect(o.wires, moved, pins, false))
                    best = o;
            if (best == null)
                return null;
            wires = best.wires;
            cost += best.cost;
        }
        Arrays.fill(moved, true);
        return isCorrect(wires, moved, pins, true) ? wires : null;
    }

    private Vector target(int i) {
        return newPins.get(i).add(shift);
    }

    private List<Vector> pinPositions() {
        ArrayList<Vector> pins = new ArrayList<>();
        for (Pin p : part.getPins())
            pins.add(p.getPos());
        return pins;
    }

    /**
     * A loose wire that ends where the new part has a pin ends earlier, so that it does not touch the pin.
     *
     * @return null if this is not possible
     */
    private List<Wire> shortenLooseWires(List<Vector> pins) {
        List<Wire> wires = before;
        for (Vector end : looseEnds) {
            if (!pins.contains(end))
                continue;
            List<Wire> here = wiresAt(wires, end);
            // Another loose end on the same wire has already removed it.
            if (here.isEmpty())
                continue;
            Vector far = otherEnd(here.get(0), end);
            Vector step = direction(end, far);
            if (here.size() != 1 || others.contains(end) || step == null)
                return null;
            ArrayList<Wire> next = new ArrayList<>(wires);
            next.remove(here.get(0));
            // On another wire the end would connect to it, so it goes back to the next free place.
            Vector shorter = end.add(step.mul(SIZE));
            while (step.equals(direction(shorter, far))
                    && (isOnAnyWire(shorter, next) || others.contains(shorter) || pins.contains(shorter)))
                shorter = shorter.add(step.mul(SIZE));
            if (step.equals(direction(shorter, far)))
                next.add(new Wire(shorter, far));
            else if (tunnels.contains(far) && wiresAt(next, far).isEmpty())
                // Without a free place this piece goes away, but a tunnel without a wire is an error.
                return null;
            wires = new WireConsistencyChecker(next).check();
        }
        return wires;
    }

    // ---------- ways to connect one pin ----------

    private List<Option> options(Vector from, Vector to, List<Wire> wires) {
        ArrayList<Option> options = new ArrayList<>();
        List<Wire> here = wiresAt(wires, from);
        if (here.size() == 1 && !others.contains(from))
            moveWireEnd(here.get(0), from, to, wires, options);
        // The wires stay, and a new piece leads to the new place of the pin.
        addPath(options, wires, 0, from, to);
        addPath(options, wires, 0, from, new Vector(to.x, from.y), to);
        addPath(options, wires, 0, from, new Vector(from.x, to.y), to);
        Vector out = outward(to);
        for (int i = 1; i <= MAX_DETOUR; i++) {
            Vector a = to.add(out.mul(SIZE * i));
            addPath(options, wires, 0, from, out.x == 0 ? new Vector(from.x, a.y) : new Vector(a.x, from.y), a, to);
        }
        return options;
    }

    private void moveWireEnd(Wire wire, Vector from, Vector to, List<Wire> wires, List<Option> options) {
        Vector far = otherEnd(wire, from);
        Vector step = direction(from, far);
        if (step == null)
            return;
        ArrayList<Wire> rest = new ArrayList<>(wires);
        rest.remove(wire);
        boolean sameLine = step.x == 0 ? from.x == to.x : from.y == to.y;
        if (sameLine) {
            // The wire gets longer or shorter.
            if (to.equals(far) || step.equals(direction(to, far)))
                addPath(options, rest, -BEND_COST, to, far);
            return;
        }
        // The wire goes to the side before it reaches the part.
        Vector corner = from;
        for (int i = 1; i <= MAX_DETOUR && !corner.equals(far); i++) {
            corner = corner.add(step.mul(SIZE));
            addPath(options, rest, 0, far, corner, step.x == 0 ? new Vector(to.x, corner.y) : new Vector(corner.x, to.y), to);
        }
        // The whole wire moves to the side, and the next wire follows.
        Vector moved = far.add(to.sub(from));
        List<Wire> next = wiresAt(rest, far);
        if (next.size() == 1 && !others.contains(far)) {
            Vector end = otherEnd(next.get(0), far);
            boolean follows = !moved.equals(end) && direction(far, end) != null && direction(far, end).equals(direction(far, moved))
                    && direction(far, end).equals(direction(moved, end));
            if (follows)
                rest.remove(next.get(0));
            addPath(options, rest, -2 * BEND_COST, to, moved, follows ? end : far);
        }
    }

    /** Adds a way if all its pieces are horizontal or vertical, or if it has only one piece in the direction of the pins. */
    private void addPath(List<Option> options, List<Wire> wires, int bonus, Vector... points) {
        ArrayList<Wire> result = new ArrayList<>(wires);
        int c = bonus;
        for (int i = 1; i < points.length; i++) {
            Vector a = points[i - 1];
            Vector b = points[i];
            if (a.equals(b))
                continue;
            if (direction(a, b) == null || coversPin(a, b))
                return;
            result.add(new Wire(a, b));
            c += BEND_COST + (crossesPart(a, b) ? OVERLAP_COST / 10 : 0);
            c += bonus < 0 ? 0 : Math.abs(a.x - b.x) + Math.abs(a.y - b.y);
        }
        options.add(new Option(new WireConsistencyChecker(result).check(), Math.max(0, c)));
    }

    /** A wire over a pin looks connected, and the next wire from this pin would connect it. */
    private boolean coversPin(Vector a, Vector b) {
        for (Vector pin : others)
            // A pin that had a wire over it before the swap is not worse now.
            if (isInside(pin, a, b) && !isInsideAny(pin, before))
                return true;
        for (Vector pin : pinPositions())
            if (isInside(pin, a, b))
                return true;
        return false;
    }

    private static boolean isInside(Vector pin, Vector a, Vector b) {
        return direction(a, pin) != null && direction(a, pin).equals(direction(pin, b));
    }

    private static boolean isInsideAny(Vector pin, List<Wire> wires) {
        for (Wire w : wires)
            if (isInside(pin, w.p1, w.p2))
                return true;
        return false;
    }

    private boolean crossesPart(Vector a, Vector b) {
        GraphicMinMax mm = part.getMinMax(false);
        return Math.max(a.x, b.x) > mm.getMin().x + 2 && Math.min(a.x, b.x) < mm.getMax().x - 2
                && Math.max(a.y, b.y) > mm.getMin().y + 2 && Math.min(a.y, b.y) < mm.getMax().y - 2;
    }

    /** The direction that leads away from the part, seen from one of its pins. */
    private Vector outward(Vector pin) {
        GraphicMinMax mm = part.getMinMax(false);
        int left = Math.abs(pin.x - mm.getMin().x);
        int right = Math.abs(mm.getMax().x - pin.x);
        int top = Math.abs(pin.y - mm.getMin().y);
        int bottom = Math.abs(mm.getMax().y - pin.y);
        int min = Math.min(Math.min(left, right), Math.min(top, bottom));
        if (min == left)
            return new Vector(-1, 0);
        if (min == right)
            return new Vector(1, 0);
        return new Vector(0, min == top ? -1 : 1);
    }

    private static boolean isOnAnyWire(Vector pos, List<Wire> wires) {
        for (Wire w : wires)
            if (pos.equals(w.p1) || pos.equals(w.p2) || isInside(pos, w.p1, w.p2))
                return true;
        return false;
    }

    private static List<Wire> wiresAt(List<Wire> wires, Vector pos) {
        ArrayList<Wire> found = new ArrayList<>();
        for (Wire w : wires)
            if (w.p1.equals(pos) || w.p2.equals(pos))
                found.add(w);
        return found;
    }

    private static Vector otherEnd(Wire w, Vector end) {
        return w.p1.equals(end) ? w.p2 : w.p1;
    }

    /** One step of length 1 from a to b, or null if the way is not horizontal or vertical. */
    private static Vector direction(Vector a, Vector b) {
        if (a.equals(b) || (a.x != b.x && a.y != b.y))
            return null;
        return new Vector(Integer.signum(b.x - a.x), Integer.signum(b.y - a.y));
    }

    // ---------- check of the connections ----------

    /**
     * Compares the connections of all pins with those before the swap.
     *
     * @param wires the new wires
     * @param moved the pins that already have their new place
     * @param pins  the positions of all pins of the new part
     * @param all   true if no pin is left to move
     */
    private boolean isCorrect(List<Wire> wires, boolean[] moved, List<Vector> pins, boolean all) {
        Nets after = new Nets(wires);
        HashMap<Vector, Vector> forward = new HashMap<>();
        HashMap<Vector, Vector> backward = new HashMap<>();
        for (Vector pin : others)
            if (!isSameNet(forward, backward, netsBefore.find(pin), after.find(pin)))
                return false;
        for (Vector end : looseEnds)
            // Where the new part has a pin, the loose wire was shortened.
            if (!pins.contains(end) && !isSameNet(forward, backward, netsBefore.find(end), after.find(end)))
                return false;
        for (int i = 0; i < oldPins.size(); i++) {
            boolean done = moved[i] || oldPins.get(i).equals(target(i)) || !isConnected(oldPins.get(i));
            Vector pos = done ? target(i) : oldPins.get(i);
            if (!isSameNet(forward, backward, netsBefore.find(oldPins.get(i)), after.find(pos)))
                return false;
            if (!isConnected(oldPins.get(i)) && after.hasWire(pos))
                return false;
        }
        if (all) {
            for (Vector pin : unusedPins) {
                Vector pos = pin.add(shift);
                if (after.hasWire(pos) || others.contains(pos) || isInsideAny(pos, wires))
                    return false;
            }
            for (int i = 0; i < oldPins.size(); i++)
                if (isInsideAny(target(i), wires) && !isInsideAny(oldPins.get(i), before))
                    return false;
        }
        return true;
    }

    private static boolean isSameNet(Map<Vector, Vector> forward, Map<Vector, Vector> backward, Vector a, Vector b) {
        Vector knownB = forward.putIfAbsent(a, b);
        Vector knownA = backward.putIfAbsent(b, a);
        return (knownB == null || knownB.equals(b)) && (knownA == null || knownA.equals(a));
    }

    private static final class Option {
        private final List<Wire> wires;
        private final int cost;

        private Option(List<Wire> wires, int cost) {
            this.wires = wires;
            this.cost = cost;
        }
    }

    /** Wires connect at their ends only, as in {@link de.neemann.digital.draw.model.NetList}. */
    private static final class Nets {
        private final HashMap<Vector, Vector> parents = new HashMap<>();

        private Nets(List<Wire> wires) {
            for (Wire w : wires) {
                Vector a = find(w.p1);
                Vector b = find(w.p2);
                parents.putIfAbsent(a, a);
                parents.put(b, a);
                parents.putIfAbsent(w.p2, a);
            }
        }

        private boolean hasWire(Vector pos) {
            return parents.containsKey(pos);
        }

        private Vector find(Vector pos) {
            Vector p = pos;
            while (parents.containsKey(p) && !parents.get(p).equals(p))
                p = parents.get(p);
            Vector root = p;
            // Shorter ways for the next search.
            p = pos;
            while (parents.containsKey(p) && !parents.get(p).equals(root))
                p = parents.put(p, root);
            return root;
        }
    }
}
