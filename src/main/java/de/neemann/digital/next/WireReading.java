/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.Model;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.Signal;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Tunnel;
import de.neemann.digital.draw.elements.VisualElement;
import org.json.JSONObject;

import java.util.IdentityHashMap;
import java.util.Map;

/** Resolve names once per simulation. A wire and its tunnel share the same model value. */
final class WireReading {
    private final Map<ObservableValue, String> names = new IdentityHashMap<>();

    WireReading(Circuit circuit, Model model) {
        for (VisualElement part : circuit.getElements())
            if (part.equalsDescription(Tunnel.DESCRIPTION) && part.getIOState() != null) {
                String name = part.getElementAttributes().get(Keys.NETNAME).trim();
                if (!name.isEmpty())
                    names.putIfAbsent(part.getIOState().getInput(0), name);
            }
        for (Signal signal : model.getSignalsCopy())
            if (signal.getName() != null && !signal.getName().isEmpty())
                names.putIfAbsent(signal.getValue(), signal.getName());
    }

    JSONObject read(ObservableValue value) {
        // getValue() substitutes random bits on high-impedance lines.
        return new JSONObject().put("name", names.getOrDefault(value, ""))
                .put("bits", value.getBits())
                .put("value", Long.toUnsignedString(value.getValueHighZIsZero()))
                .put("floating", Long.toUnsignedString(value.getHighZ()));
    }
}
