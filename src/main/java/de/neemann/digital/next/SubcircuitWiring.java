/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.PinException;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.model.Net;
import de.neemann.digital.draw.model.NetList;

import java.io.IOException;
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

    SubcircuitWiring(Circuit circuit) {
        this.circuit = circuit;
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

    void connect(Net net, Vector end, List<Vector> pins) {
        List<Vector> points = new ArrayList<>(pins);
        points.add(end);
        expected.put(net, points);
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

    void verify() throws PinException, IOException {
        circuit.elementsMoved();
        NetList actual = new NetList(circuit);
        Set<Net> seen = new HashSet<>();
        for (List<Vector> points : expected.values()) {
            Net net = actual.getNetOfPos(points.get(0));
            if (net == null || !seen.add(net) || !points.stream().allMatch(net::contains))
                throw conflict();
        }
        for (Vector p : unused)
            if (actual.getNetOfPos(p) != null)
                throw conflict();
    }

    private IOException conflict() {
        return new IOException("Cannot reconnect the wires safely. Leave more space around the selection.");
    }
}
