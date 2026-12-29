/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.Model;
import de.neemann.digital.core.NodeException;
import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.element.PinDescription;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.PinException;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.library.ElementNotFoundException;
import de.neemann.digital.draw.model.ModelCreator;
import de.neemann.digital.draw.model.ModelEntry;
import de.neemann.digital.draw.model.Net;
import de.neemann.digital.draw.model.NetList;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static de.neemann.digital.draw.shapes.GenericShape.SIZE;

/** Runs only the connection phases of ModelCreator. Never initialize devices or start clocks. */
final class WiringCheck {
    private final JSONArray findings = new JSONArray();
    private final Set<Pin> failed = new HashSet<>();
    private final HashMap<Vector, Integer> ends = new HashMap<>();

    static void register(Sidecar sidecar, HashMap<String, Sidecar.Handler> handlers) {
        ExecutorService checks = Executors.newSingleThreadExecutor(r -> {
            Thread worker = new Thread(r, "wiring-check");
            worker.setDaemon(true);
            return worker;
        });
        handlers.put("doc.wiring", p -> {
            DocumentSession d = sidecar.doc(p);
            if (sidecar.getSimulations().containsKey(d.getId()) || d.getRevision() != p.getInt("revision"))
                return new JSONArray();
            // Copy on the request thread. The worker must not share mutable shapes or the library.
            Circuit copy = d.getCircuit().createDeepCopy();
            File root = d.getLibrary().getRootFilePath();
            return CompletableFuture.supplyAsync(() -> inspect(copy, root), checks);
        });
    }

    static JSONArray inspect(Circuit copy, File root) {
        WiringCheck check = new WiringCheck();
        try {
            check.inspectCopy(new DocumentSession(0, copy, root));
        } catch (Exception ignored) {
            // Unsupported components and model construction failures belong to simulation startup.
        }
        return check.findings;
    }

    private void inspectCopy(DocumentSession doc) throws Exception {
        Circuit copy = doc.getCircuit();
        if (copy.getAttributes().get(Keys.IS_GENERIC))
            return; // A generic program can change the drawing and its coordinates.
        for (VisualElement part : copy.getElements()) {
            try {
                doc.getLibrary().getElementType(part.getElementName(), part.getElementAttributes());
            } catch (ElementNotFoundException e) {
                add(part.getPos(), "error", e.getMessage());
            }
        }
        if (findings.length() > 0)
            return;
        for (Wire wire : copy.getWires()) {
            ends.merge(wire.p1, 1, Integer::sum);
            ends.merge(wire.p2, 1, Integer::sum);
        }
        for (VisualElement part : copy.getElements())
            for (Pin pin : part.getPins())
                ends.remove(pin.getPos());

        NetList nets = createNets(copy);
        ModelCreator creator = new ModelCreator(copy, doc.getLibrary(), false, nets, "", 0, null);
        Model model = new Model().setRootPath(copy.getOrigin()).setAllowGlobalValues(true);
        for (Net net : nets)
            connect(net, model);
        for (ModelEntry entry : creator) {
            checkInputs(entry);
            if (entry.getVisualElement() == entry.getContainingVisualElement())
                for (Pin pin : entry.getPins())
                    if (pin.getDirection() == Pin.Direction.output && nearEnd(pin.getPos()) && nets.getNetOfPin(pin) == null)
                        add(pin.getPos(), "nearOutput", pin.getName());
        }
    }

    /** A tunnel without a wire stops the net list. Mark it, leave it out and check the rest. */
    private NetList createNets(Circuit copy) throws PinException {
        while (true) {
            try {
                return new NetList(copy);
            } catch (PinException e) {
                VisualElement part = e.getVisualElement();
                if (part == null || !copy.getElements().remove(part))
                    throw e;
                add(part.getPos(), "error", e.getMessage());
            }
        }
    }

    private void connect(Net net, Model model) {
        Vector pos;
        if (net.getVisualElement() != null)
            pos = net.getVisualElement().getPos();
        else if (net.getWires() != null && !net.getWires().isEmpty())
            pos = net.getWires().get(0).p1;
        else if (!net.getPins().isEmpty())
            pos = net.getPins().get(0).getPos();
        else
            return;
        try {
            net.interconnect(model, true);
            // Outputs that start with high impedance or have a pull resistor are made to share a wire.
            if (net.getPins().stream().filter(p -> p.getDirection() == Pin.Direction.output
                    && p.getPullResistor() == PinDescription.PullResistor.none && !p.getValue().isHighZ()).count() > 1)
                add(pos, "shared", "");
        } catch (PinException e) {
            failed.addAll(net.getPins());
            add(pos, "error", e.getMessage());
        }
    }

    private void checkInputs(ModelEntry entry) {
        for (Pin pin : entry.getPins())
            if (failed.contains(pin))
                return; // Avoid secondary errors on a net that could not be connected.
        VisualElement part = entry.getContainingVisualElement();
        try {
            entry.applyInputs();
        } catch (PinException e) {
            if (part == entry.getVisualElement()) {
                boolean open = false;
                for (Pin pin : entry.getPins())
                    if (pin.getDirection() == Pin.Direction.input && pin.getValue() == null) {
                        Vector pos = pin.getPos();
                        add(pos, nearEnd(pos) ? "gap" : "open", pin.getName());
                        open = true;
                    }
                if (open)
                    return;
            }
            add(part.getPos(), "error", e.getMessage());
        } catch (NodeException e) {
            add(part.getPos(), "error", e.getMessage());
        }
    }

    private boolean nearEnd(Vector p) {
        return loose(p.add(SIZE, 0)) || loose(p.add(-SIZE, 0))
                || loose(p.add(0, SIZE)) || loose(p.add(0, -SIZE));
    }

    private boolean loose(Vector p) {
        return ends.getOrDefault(p, 0) == 1;
    }

    private void add(Vector pos, String kind, String detail) {
        findings.put(new JSONObject().put("x", pos.x).put("y", pos.y)
                .put("kind", kind).put("detail", detail));
    }
}
