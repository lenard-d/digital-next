/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.BitsException;
import de.neemann.digital.core.ObservableValue;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.element.ElementAttributes;
import de.neemann.digital.core.pld.PullDown;
import de.neemann.digital.core.pld.PullUp;
import de.neemann.digital.core.switching.Switch;
import de.neemann.digital.core.wiring.Splitter;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.IOState;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.model.ModelEntry;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Index the flattened model once per simulation. Only inspect values under SyncAccess.read. */
final class WireTrace {
    private static final int MAX_STEPS = 2000;
    private static final class Output {
        private final ModelEntry entry;
        private final Pin pin;

        private Output(ModelEntry entry, Pin pin) {
            this.entry = entry;
            this.pin = pin;
        }
    }
    private static final class Signal {
        private final ObservableValue net;
        private final int bit;

        private final Signal parent;

        private Signal(ObservableValue net, int bit, Signal parent) {
            this.parent = parent;
            this.net = net;
            this.bit = bit;
        }
    }

    private final Circuit circuit;
    private final Map<VisualElement, Integer> elements = new IdentityHashMap<>();
    private final Map<ObservableValue, List<Integer>> wires = new IdentityHashMap<>();
    private final Map<ObservableValue, List<Output>> drivers = new IdentityHashMap<>();

    WireTrace(Circuit circuit, Iterable<ModelEntry> entries) {
        this.circuit = circuit;
        for (int i = 0; i < circuit.getElements().size(); i++)
            elements.put(circuit.getElements().get(i), i);
        for (int i = 0; i < circuit.getWires().size(); i++)
            wires.computeIfAbsent(circuit.getWires().get(i).getValue(), k -> new ArrayList<>()).add(i);
        for (ModelEntry entry : entries)
            for (Pin pin : entry.getPins())
                if (pin.getReaderValue() != null)
                    drivers.computeIfAbsent(pin.getReaderValue(), k -> new ArrayList<>()).add(new Output(entry, pin));
    }

    JSONObject inspect(int wire, int bit, boolean pending) {
        ObservableValue net = circuit.getWires().get(wire).getValue();
        int bits = net == null ? 1 : net.getBits();
        if (bit < 0 || bit >= bits)
            throw new IllegalArgumentException("Invalid bit");
        Walk walk = new Walk();
        walk.lines.add(wire);
        walk.queue.add(new Signal(net, bit, null));
        while (!walk.queue.isEmpty() && walk.steps.length() < MAX_STEPS)
            walk.visit(walk.queue.remove(), pending);
        if (!walk.queue.isEmpty())
            walk.add("traceLimit", "", bit, "?");
        return new JSONObject().put("bits", bits).put("steps", walk.steps)
                .put("elements", walk.parts).put("wires", walk.lines);
    }

    // getValue() consumes random bits on high impedance inputs.
    private static String value(ObservableValue signal, int bit) {
        long mask = 1L << bit;
        if ((signal.getHighZ() & mask) != 0)
            return "Z";
        return (signal.getValueHighZIsZero() & mask) == 0 ? "0" : "1";
    }

    private final class Walk {
        private Signal current;
        private final ArrayDeque<Signal> queue = new ArrayDeque<>();
        private final Map<ObservableValue, Long> seen = new IdentityHashMap<>();
        private final Set<Integer> lines = new LinkedHashSet<>();
        private final Set<Integer> parts = new LinkedHashSet<>();
        private final JSONArray steps = new JSONArray();

        private JSONObject add(String reason, String name, int bit, String state) {
            JSONObject step = new JSONObject().put("reason", reason).put("name", name).put("bit", bit).put("state", state);
            steps.put(step);
            return step;
        }

        private void visit(Signal signal, boolean pending) {
            current = signal;
            ObservableValue net = signal.net;
            int bit = signal.bit;
            List<Output> outputs = drivers.get(net);
            if (outputs == null) {
                add("traceOpen", "", bit, "?");
                return;
            }
            lines.addAll(wires.getOrDefault(net, Collections.emptyList()));
            long visited = seen.getOrDefault(net, 0L);
            seen.put(net, visited | (1L << bit));
            if ((visited & (1L << bit)) != 0) {
                String reason = "traceSeen";
                for (Signal parent = signal.parent; parent != null; parent = parent.parent)
                    if (parent.net == net && parent.bit == bit) {
                        reason = "traceFeedback";
                        break;
                    }
                add(reason, name(outputs.get(0)), bit, value(net, bit));
                return;
            }
            Set<String> active = new HashSet<>();
            for (Output out : outputs) {
                String state = value(out.pin.getValue(), bit);
                if (!state.equals("Z"))
                    active.add(state);
            }
            if (active.size() > 1)
                add("traceConflict", "", bit, "?");
            if (active.isEmpty())
                add(value(net, bit).equals("Z") ? "traceFloating" : "tracePull", "", bit, value(net, bit));
            for (Output out : outputs) {
                if (steps.length() >= MAX_STEPS) {
                    add("traceLimit", "", bit, "?");
                    break;
                }
                ModelEntry entry = out.entry;
                Integer index = elements.get(entry.getContainingVisualElement());
                if (index != null)
                    parts.add(index);
                String state = value(out.pin.getValue(), bit);
                JSONObject step = add("traceBlackBox", name(out), bit, state);
                if (pending)
                    step.put("reason", "tracePending");
                else if (entry.getElement() instanceof PullUp || entry.getElement() instanceof PullDown) {
                    String bias = entry.getElement() instanceof PullUp ? "1" : "0";
                    step.put("reason", "traceResistor").put("detail", bias).put("state", value(net, bit));
                } else if (entry.getElement() instanceof Switch) {
                    boolean closed = ((Switch) entry.getElement()).isClosed();
                    step.put("reason", closed ? "traceClosed" : "traceSwitchOpen").put("state", value(net, bit));
                    if (closed)
                        followSwitch(out, signal);
                } else
                    explain(out, bit, step);
            }
        }

        private String name(Output out) {
            ModelEntry entry = out.entry;
            VisualElement owner = entry.getContainingVisualElement();
            Integer index = elements.get(owner);
            VisualElement part = entry.getVisualElement();
            String name = part.getElementName() + " " + part.getElementAttributes().getLabel();
            if (index != null)
                name = "#" + (index + 1) + " " + name;
            if (owner != part && owner != null)
                name = owner.getElementName() + " " + owner.getElementAttributes().getLabel() + " / " + name;
            return name.trim() + " · " + out.pin.getName();
        }

        private void followSwitch(Output out, Signal signal) {
            // PlainSwitch lists A1, B1, A2, B2, ... in the same order on both sides.
            IOState io = out.entry.getIoState();
            for (int i = 0; i < io.outputCount(); i++)
                if (io.getOutput(i) == out.pin.getValue()) {
                    ObservableValue opposite = io.getInput(i ^ 1);
                    if (opposite != null && (signal.parent == null || signal.parent.net != opposite))
                        queue.add(new Signal(opposite, signal.bit, signal));
                    return;
                }
        }

        private void input(ModelEntry entry, int index, int bit) {
            Pin pin = entry.getInputPin(index);
            if (pin.getValue() != entry.getIoState().getInput(index))
                add("traceInverted", pin.getName(), bit, value(entry.getIoState().getInput(index), bit));
            queue.add(new Signal(pin.getValue(), bit, current));
        }

        private void explain(Output out, int bit, JSONObject step) {
            ModelEntry entry = out.entry;
            IOState io = entry.getIoState();
            Class<?> component = entry.getElement().getClass();
            if (!component.getName().startsWith("de.neemann.digital.core."))
                return;
            String type = component.getSimpleName();
            if (type.startsWith("Flipflop")) {
                step.put("reason", type.endsWith("Async") ? "traceStored" : "traceClock");
                return;
            }
            switch (type) {
                case "In":
                case "Clock":
                case "Const":
                case "Ground":
                case "VDD":
                    step.put("reason", "traceSource");
                    break;
                case "Not":
                    step.put("reason", "traceInverted");
                    input(entry, 0, bit);
                    break;
                case "And":
                case "NAnd":
                case "Or":
                case "NOr":
                case "XOr":
                case "XNOr":
                    gate(entry, type, bit, step);
                    break;
                case "BusSplitter":
                    bus(out, bit, step);
                    break;
                case "BitSelector":
                case "Multiplexer":
                    boolean bitSelector = type.equals("BitSelector");
                    int address = bitSelector ? 1 : 0;
                    ObservableValue selector = io.getInput(address);
                    if (selector.getHighZ() != 0) {
                        step.put("reason", "traceUnknown");
                        return;
                    }
                    int selected = (int) selector.getValueHighZIsZero();
                    step.put("reason", bitSelector ? "traceBit" : "traceMux").put("detail", selected);
                    if (bitSelector)
                        input(entry, 0, selected);
                    else
                        input(entry, selected + 1, bit);
                    for (int i = 0; i < selector.getBits(); i++)
                        input(entry, address, i);
                    break;
                case "Driver":
                case "DriverInvSel":
                    if (io.getInput(1).getHighZ() != 0) {
                        step.put("reason", "traceUnknown");
                        break;
                    }
                    boolean off = step.getString("state").equals("Z");
                    boolean invert = entry.getVisualElement().getElementAttributes().get(Keys.INVERT_DRIVER_OUTPUT);
                    step.put("reason", off ? "traceOff" : invert ? "traceOnInv" : "traceOn");
                    input(entry, 1, 0);
                    if (!off)
                        input(entry, 0, bit);
                    break;
                case "Splitter":
                    split(out, bit, step);
                    break;
                default:
                    break;
            }
        }

        private void gate(ModelEntry entry, String type, int bit, JSONObject step) {
            IOState io = entry.getIoState();
            String decisive = type.endsWith("And") ? "0" : type.equals("Or") || type.equals("NOr") ? "1" : "";
            List<String> states = new ArrayList<>();
            for (int i = 0; i < io.inputCount(); i++)
                states.add(value(io.getInput(i), bit));
            boolean forced = states.contains(decisive);
            step.put("reason", forced ? "traceForced" : states.contains("Z") ? "traceUnknown" : "traceInputs")
                    .put("detail", forced ? decisive : String.join(", ", states));
            for (int i = 0; i < states.size(); i++)
                if (!forced || states.get(i).equals(decisive))
                    input(entry, i, bit);
        }

        private void bus(Output out, int bit, JSONObject step) {
            IOState io = out.entry.getIoState();
            input(out.entry, 0, 0);
            if (io.getInput(0).getHighZ() != 0) {
                step.put("reason", "traceUnknown");
                return;
            }
            boolean toPins = io.getInput(0).getValueHighZIsZero() == 1;
            if (toPins == (out.pin.getValue() == io.getOutput(0))) {
                step.put("reason", "traceOff");
                return;
            }
            if (toPins) {
                for (int i = 1; i < io.outputCount(); i++)
                    if (io.getOutput(i) == out.pin.getValue())
                        bit = i - 1;
            }
            step.put("reason", "traceBit").put("detail", bit);
            queue.add(toPins ? new Signal(io.getInput(1), bit, current) : new Signal(io.getInput(bit + 2), 0, current));
        }

        private void split(Output out, int bit, JSONObject step) {
            ModelEntry entry = out.entry;
            ElementAttributes attributes = entry.getVisualElement().getElementAttributes();
            IOState io = entry.getIoState();
            try {
                for (int i = 0; i < io.outputCount(); i++) {
                    if (io.getOutput(i) != out.pin.getValue())
                        continue;
                    int position = new Splitter.Ports(attributes.get(Keys.OUTPUT_SPLIT)).getPort(i).getPos() + bit;
                    int index = 0;
                    for (Splitter.Port port : new Splitter.Ports(attributes.get(Keys.INPUT_SPLIT))) {
                        int offset = position - port.getPos();
                        if (offset >= 0 && offset < port.getBits()) {
                            step.put("reason", "traceSplit").put("detail", port.getName() + " [" + offset + "]");
                            input(entry, index, offset);
                            return;
                        }
                        index++;
                    }
                }
            } catch (BitsException invalid) {
                step.put("reason", "traceUnknown");
            }
        }
    }
}
