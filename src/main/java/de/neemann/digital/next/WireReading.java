/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.Model;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.Signal;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.PinException;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.model.Net;
import de.neemann.digital.draw.model.NetList;
import org.json.JSONObject;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Resolve names once per simulation. Tunnel names come from the drawn net, because a subcircuit
 * that only passes a signal through gives two nets the same model value.
 */
final class WireReading {
    private final Map<Wire, String> tunnels = new IdentityHashMap<>();
    private final Map<ObservableValue, String> names = new IdentityHashMap<>();

    WireReading(Circuit circuit, Model model) throws PinException {
        for (Net net : new NetList(circuit))
            // a pin without a wire makes a net without a wire list
            if (net.getWires() != null && !net.getLabels().isEmpty()) {
                String name = Collections.min(net.getLabels());
                for (Wire wire : net.getWires())
                    tunnels.put(wire, name);
            }
        for (Signal signal : model.getSignalsCopy())
            if (signal.getName() != null && !signal.getName().isEmpty())
                names.putIfAbsent(signal.getValue(), signal.getName());
    }

    JSONObject read(Wire wire) {
        ObservableValue value = wire.getValue();
        String name = tunnels.get(wire);
        // getValue() substitutes random bits on high-impedance lines.
        return new JSONObject().put("name", name != null ? name : names.getOrDefault(value, ""))
                .put("bits", value.getBits())
                .put("value", Long.toUnsignedString(value.getValueHighZIsZero()))
                .put("floating", Long.toUnsignedString(value.getHighZ()));
    }
}
