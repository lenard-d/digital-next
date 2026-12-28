/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.Keys;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.graphics.GraphicMinMax;
import de.neemann.digital.draw.shapes.ShapeFactory;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.PinException;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.model.Net;
import de.neemann.digital.draw.model.NetList;

import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Check the partition of pin positions after Digital normalizes bends and junctions. */
final class SubcircuitWiring {
    private final Circuit circuit;
    private final Map<Net, List<Vector>> expected = new HashMap<>();
    private final Set<Integer> bends = new HashSet<>();
    private final Set<Vector> unused = new HashSet<>();

    private final ShapeFactory shapes;
    private final List<Wire> original = new ArrayList<>();
    private final Set<Net> retained = new HashSet<>();
    private int count;
    private int existingParts;
    private final Set<Vector> coveredPins = new HashSet<>();
    private final List<Rectangle2D> bodies = new ArrayList<>();

    SubcircuitWiring(Circuit circuit, ShapeFactory shapes) {
        this.circuit = circuit;
        this.shapes = shapes;
    }

    void markExistingParts() {
        existingParts = circuit.getElements().size();
        for (VisualElement part : circuit.getElements()) {
            GraphicMinMax box = part.getMinMax(false);
            if (box.getMin() == null)
                continue;
            // Leave room at the edges for wires to meet the pins.
            int width = box.getMax().x - box.getMin().x;
            int height = box.getMax().y - box.getMin().y;
            if (width > 8 && height > 8)
                bodies.add(new Rectangle2D.Double(box.getMin().x + 4, box.getMin().y + 4, width - 8, height - 8));
        }
    }

    void start() {
        original.clear();
        original.addAll(circuit.getWires());
        coveredPins.clear();
        for (VisualElement part : circuit.getElements().subList(0, existingParts))
            for (Pin pin : part.getPins())
                if (covered(pin.getPos()))
                    coveredPins.add(pin.getPos());
        retained.addAll(expected.keySet());
        count = circuit.getElements().size();
    }

    void reset() {
        circuit.getElements().subList(count, circuit.getElements().size()).clear();
        circuit.getWires().clear();
        circuit.getWires().addAll(original);
        expected.keySet().retainAll(retained);
        bends.clear();
    }

    static List<Vector> positions(Circuit circuit, Vector origin) {
        List<Vector> choices = new ArrayList<>();
        choices.add(origin);
        for (int r : new int[]{20, 40, 60, 100, 160, 240, 400})
            for (int x : new int[]{0, -r, r})
                for (int y : new int[]{0, -r, r})
                    if (x != 0 || y != 0)
                        choices.add(origin.add(x, y));
        int right = origin.x;
        for (VisualElement part : circuit.getElements())
            right = Math.max(right, part.getMinMax(false).getMax().x);
        for (Wire wire : circuit.getWires())
            right = Math.max(right, Math.max(wire.p1.x, wire.p2.x));
        choices.add(new Vector(Math.floorDiv(right, 20) * 20 + 160, origin.y));
        return choices;
    }

    boolean free(VisualElement block, boolean tunnels) {
        GraphicMinMax box = block.getMinMax(false);
        for (VisualElement part : circuit.getElements()) {
            int margin = tunnels ? 100 : 5;
            GraphicMinMax other = part.getMinMax(tunnels);
            if (other.getMin().x <= box.getMax().x + margin && other.getMax().x >= box.getMin().x - margin
                    && other.getMin().y <= box.getMax().y + 5 && other.getMax().y >= box.getMin().y - 5)
                return false;
        }
        return !crosses(block);
    }

    boolean crosses(VisualElement block) {
        GraphicMinMax box = block.getMinMax(false);
        int x = block.getPos().x;
        int right = x;
        for (Pin pin : block.getPins())
            right = Math.max(right, pin.getPos().x);
        if (right == x)
            right = box.getMax().x;
        Rectangle2D body = new Rectangle2D.Double(x + 1, box.getMin().y, Math.max(1, right - x - 2),
                box.getMax().y - box.getMin().y);
        for (Wire w : circuit.getWires())
            if (body.intersectsLine(w.p1.x, w.p1.y, w.p2.x, w.p2.y))
                return true;
        return false;
    }

    void tunnel(Vector pos, String label, boolean left) {
        VisualElement part = new VisualElement("Tunnel").setShapeFactory(shapes).setPos(pos).setRotation(left ? 2 : 0);
        part.getElementAttributes().set(Keys.NETNAME, label);
        circuit.add(part);
    }

    void link(Net net, Vector end, List<Vector> pins, String label, boolean left) {
        tunnel(end, label, left);
        expect(net, end, pins);
    }

    void unused(Vector pos) {
        unused.add(pos);
    }

    void keep(Net net) {
        List<Vector> points = new ArrayList<>();
        for (Pin pin : net.getPins())
            points.add(pin.getPos());
        if (net.getWires() != null)
            for (Wire wire : net.getWires()) {
                points.add(wire.p1);
                points.add(wire.p2);
            }
        expected.put(net, points);
    }

    private void expect(Net net, Vector end, List<Vector> pins) {
        List<Vector> points = new ArrayList<>(pins);
        points.add(end);
        expected.put(net, points);
    }

    void connect(Net net, Vector end, List<Vector> pins) {
        expect(net, end, pins);
        for (Vector pin : pins) {
            if (pin.y == end.y || pin.x == end.x) {
                line(end, pin);
                continue;
            }
            int x = bendColumn(end, pin, pins.size() == 1);
            Vector a = new Vector(x, end.y);
            Vector b = new Vector(x, pin.y);
            line(end, a);
            line(a, b);
            line(b, pin);
        }
    }

    // Prefer a separate column for each bend. A rotated gate can have both inputs on the same row.
    private int bendColumn(Vector end, Vector pin, boolean single) {
        final int mid = Math.round((end.x + pin.x) / 40f) * 20;
        int x = mid;
        if (single && !bends.contains(pin.x)
                && (Math.abs(pin.y - end.y) > 80 || circuit.getWires().stream().anyMatch(w -> w.contains(new Vector(mid, pin.y)))))
            x = pin.x;
        int step = 20 * Integer.signum(end.x - pin.x) * Integer.signum(pin.y - end.y);
        while (bends.contains(x) && Math.abs(x + step - end.x) < Math.abs(pin.x - end.x)
                && Math.abs(x + step - pin.x) < Math.abs(pin.x - end.x))
            x += step;
        bends.add(x);
        return x;
    }

    private void line(Vector a, Vector b) {
        if (!a.equals(b))
            circuit.getWires().add(new Wire(a, b));
    }

    private boolean covered(Vector pos) {
        for (Wire wire : circuit.getWires())
            if (!pos.equals(wire.p1) && !pos.equals(wire.p2)
                    && Line2D.ptSegDistSq(wire.p1.x, wire.p1.y, wire.p2.x, wire.p2.y, pos.x, pos.y) < 1)
                return true;
        return false;
    }

    boolean valid() {
        // Check only the appended segments before Digital merges them with existing wires.
        for (Wire wire : circuit.getWires().subList(original.size(), circuit.getWires().size()))
            for (Rectangle2D body : bodies)
                if (body.intersectsLine(wire.p1.x, wire.p1.y, wire.p2.x, wire.p2.y))
                    return false;
        circuit.elementsMoved();
        NetList actual;
        try {
            actual = new NetList(circuit);
        } catch (PinException disconnectedTunnel) {
            return false;
        }
        Set<Net> seen = new HashSet<>();
        for (List<Vector> points : expected.values()) {
            Net net = actual.getNetOfPos(points.get(0));
            if (net == null || !seen.add(net) || !points.stream().allMatch(net::contains))
                return false;
        }
        // Drawing from a pin in the middle of another wire would join the two nets.
        for (int i = 0; i < circuit.getElements().size(); i++)
            for (Pin pin : circuit.getElements().get(i).getPins())
                if ((i >= existingParts || !coveredPins.contains(pin.getPos())) && covered(pin.getPos()))
                    return false;
        for (Vector p : unused)
            if (actual.getNetOfPos(p) != null)
                return false;
        return true;
    }
}
