/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.arithmetic.PRNG;
import de.neemann.digital.core.extern.External;
import de.neemann.digital.core.io.telnet.Telnet;
import de.neemann.digital.core.memory.Register;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.graphics.GraphicSVGFragment;
import de.neemann.digital.draw.model.ModelCreator;
import de.neemann.digital.draw.model.ModelEntry;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;

/** A read-only drawing made at the measurement event. No simulation replay. */
final class RecordedDrawing {
    private static final int MAX_CHARS = 128 * 1024;
    private static final int MAX_ITEMS = 500;
    private final Circuit circuit;
    private final ArrayList<Register> registers = new ArrayList<>();
    private final ArrayList<ObservableValue> observed = new ArrayList<>();
    private String unavailable;

    RecordedDrawing(Circuit circuit, ModelCreator creator, boolean realTime) {
        this.circuit = circuit;
        if (realTime)
            unavailable = "clock";
        else if (circuit.getElements().size() + circuit.getWires().size() > MAX_ITEMS)
            unavailable = "size";
        else {
            for (ModelEntry entry : creator) {
                if (entry.getContainingVisualElement() == entry.getVisualElement()) {
                    for (ObservableValue input : entry.getIoState().getInputs())
                        if (input != null)
                            observed.add(input);
                    for (ObservableValue output : entry.getIoState().getOutputs())
                        observed.add(output);
                }
                if (entry.getElement() instanceof Telnet || entry.getElement() instanceof External
                        || entry.getElement() instanceof PRNG)
                    unavailable = "device";
                if (entry.getElement() instanceof Register)
                    registers.add((Register) entry.getElement());
            }
        }
    }

    boolean enabled() {
        return unavailable == null;
    }

    Object capture() {
        if (!enabled())
            return unavailable;
        try {
            // Reading a floating bit consumes a random value in ObservableValue.getValue().
            for (ObservableValue value : observed)
                if (value.isHighZ())
                    return "floating";
            GraphicSVGFragment drawing = new GraphicSVGFragment();
            circuit.drawTo(drawing);
            String svg = drawing.take();
            if (svg.length() > MAX_CHARS || registers.size() > MAX_ITEMS)
                return "size";
            JSONArray values = new JSONArray();
            for (Register register : registers)
                values.put(new JSONArray().put(register.getLabel())
                        .put(Long.toUnsignedString(register.getValue())));
            return new JSONObject().put("svg", svg).put("registers", values);
        } catch (RuntimeException e) {
            // A part that cannot draw during an event must not stop simulation.
            unavailable = "device";
            return unavailable;
        }
    }
}
