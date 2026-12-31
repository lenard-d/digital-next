/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.Keys;
import de.neemann.digital.core.io.In;
import de.neemann.digital.core.io.Out;
import de.neemann.digital.core.wiring.Clock;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.PinException;
import de.neemann.digital.draw.elements.Tunnel;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.model.Net;
import de.neemann.digital.draw.model.NetList;
import de.neemann.digital.draw.shapes.CustomCircuitShapeType;
import de.neemann.digital.draw.shapes.MissingShape;
import de.neemann.digital.undo.Modification;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The result of Tidy: new places for the parts and new wires. It is planned on a copy and applied as one step. */
final class TidyLayout implements Modification<Circuit> {
    private static final long MAX_WORK = 5_000_000;
    private static final int MAX_ROUNDS = 4;
    private static final int MAX_PARTS = 1000;
    private static final int MAX_GRID_POINTS = 2_000_000;

    /** The ways to a better layout, the most careful one first. */
    private enum Way {
        /** Repair only what is untidy and keep all other wires. */
        KEEP,
        /** Find a new route for every untidy net. */
        REROUTE,
        /** Place all parts again. */
        LAYERS
    }

    /** Why Tidy leaves a circuit alone. */
    enum Reason {
        /** No layout is better than the one of the user. */
        UNCHANGED,
        LOCKED,
        TOO_LARGE,
        /** The places of the pins of a part are not known, because its file is missing. */
        MISSING_PART,
        /** The better layout would connect other pins than before. */
        CONNECTIONS
    }

    /** Tidy does not change the circuit. */
    static final class Refused extends Exception {
        private final Reason reason;

        private Refused(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }

        Reason reason() {
            return reason;
        }
    }

    private final String label;
    private final Vector[] moves;
    private final List<Wire> wires;

    private TidyLayout(String label, Vector[] moves, List<Wire> wires) {
        this.label = label;
        this.moves = moves;
        this.wires = wires;
    }

    /**
     * Looks for a better layout
     *
     * @param source    the circuit, it is not changed
     * @param selection the parts that may move, empty for the whole circuit
     * @param label     the name of the undo step
     * @return the better layout
     * @throws Refused if the circuit has to stay as it is
     */
    static TidyLayout plan(Circuit source, ItemSelection selection, String label) throws Refused {
        if (source.getAttributes().get(Keys.LOCKED_MODE))
            throw new Refused(Reason.LOCKED);
        if (source.getElements().size() > MAX_PARTS || TidyBoard.size(source) > MAX_GRID_POINTS)
            throw new Refused(Reason.TOO_LARGE);
        if (source.getElements().stream().anyMatch(part -> part.getShape() instanceof MissingShape))
            throw new Refused(Reason.MISSING_PART);
        TidyLayout layout;
        try {
            layout = repeat(source, selection, label);
        } catch (PinException e) {
            throw new Refused(Reason.CONNECTIONS);
        }
        if (layout == null)
            throw new Refused(Reason.UNCHANGED);
        return layout;
    }

    private static TidyLayout repeat(Circuit source, ItemSelection selection, String label) throws PinException {
        // The first step makes wires neat, and then other steps can be useful. A second click must find nothing new.
        TidyLayout all = null;
        Circuit circuit = source.createDeepCopy();
        ItemSelection selected = selection;
        for (int i = 0; i < MAX_ROUNDS; i++) {
            TidyLayout next = findBetter(circuit, selected, label, all != null);
            if (next == null)
                break;
            next.modify(circuit);
            // The wires have new numbers now.
            selected = selection.withoutWires();
            all = all == null ? next : all.then(next);
            if (selected.isEmpty() != selection.isEmpty())
                break;
        }
        return all;
    }

    private TidyLayout then(TidyLayout next) {
        Vector[] sum = new Vector[moves.length];
        for (int i = 0; i < sum.length; i++)
            sum[i] = moves[i].add(next.moves[i]);
        return new TidyLayout(label, sum, next.wires);
    }

    private static TidyLayout findBetter(Circuit source, ItemSelection selection, String label, boolean again) throws PinException {
        if (source.getElements().isEmpty())
            return null;
        // Neither search is always the better one, so try each way with both.
        List<Attempt> attempts = new ArrayList<>();
        for (Way way : Way.values())
            for (boolean compare : new boolean[]{true, false})
                attempts.add(new Attempt(source.createDeepCopy(), selection, way, compare));
        attempts.parallelStream().forEach(Attempt::run);

        List<Integer> connections = connections(source);
        TidyLayout best = null;
        long bestCost = Long.MAX_VALUE;
        boolean unsafe = false;
        for (Attempt attempt : attempts) {
            // The user knows the old arrangement. Give it up only for a clearly better one.
            if (!attempt.better || attempt.way == Way.LAYERS && attempt.cost >= bestCost / 4 * 3 || attempt.cost >= bestCost)
                continue;
            TidyLayout layout = new TidyLayout(label, attempt.board.moves(), attempt.board.wires());
            Circuit result = source.createDeepCopy();
            layout.modify(result);
            // The last word has Digital's own net list.
            if (connections.equals(connections(result))) {
                best = layout;
                bestCost = attempt.cost;
            } else
                unsafe = true;
        }
        if (best == null && unsafe && !again)
            throw new PinException("Connections changed");
        return best;
    }

    /** One way with one search. Has its own copy of the circuit, so all attempts can run at the same time. */
    private static final class Attempt {
        private final Way way;
        private final boolean compare;
        private final TidyBoard board;
        private long cost;
        private boolean better;

        private Attempt(Circuit copy, ItemSelection selection, Way way, boolean compare) {
            this.way = way;
            this.compare = compare;
            Set<VisualElement> selected = null;
            Set<Wire> selectedWires = Collections.newSetFromMap(new IdentityHashMap<>());
            if (!selection.isEmpty()) {
                selected = Collections.newSetFromMap(new IdentityHashMap<>());
                selected.addAll(selection.getElements(copy));
                selectedWires.addAll(selection.getWires(copy));
            }
            Set<VisualElement> pinned = Collections.newSetFromMap(new IdentityHashMap<>());
            // A parent circuit draws this one with its pins where the inputs and outputs are here.
            if (copy.getAttributes().get(Keys.SHAPE_TYPE) == CustomCircuitShapeType.LAYOUT)
                pinned.addAll(copy.getElements(v -> v.equalsDescription(In.DESCRIPTION) || v.equalsDescription(Clock.DESCRIPTION)
                        || v.equalsDescription(Out.DESCRIPTION)));
            board = new TidyBoard(copy, selected, selectedWires, pinned);
        }

        private void run() {
            if (way != Way.KEEP && !board.isUntidy() || way == Way.LAYERS && !board.isMostlyUntidy())
                return;
            TidySearch search = new TidySearch(board, way != Way.KEEP, compare, MAX_WORK);
            long limit = search.cost();
            if (way == Way.LAYERS) {
                limit = limit * 3 / 4;
                if (!new TidyLayers(board).place())
                    return;
            }
            search.run();
            cost = search.cost();
            better = cost < limit && (way != Way.LAYERS || search.isComplete());
        }
    }

    /**
     * Numbers the net of each pin. Uses Digital's own net list, so it does not depend on the layout code.
     * Tunnels count as pins and do not join nets here. This is stricter, and an unfinished tunnel is no error.
     */
    static List<Integer> connections(Circuit circuit) throws PinException {
        Circuit plain = new Circuit();
        plain.getWires().addAll(circuit.getWires());
        List<Pin> pins = new ArrayList<>();
        for (VisualElement part : circuit.getElements()) {
            if (!part.equalsDescription(Tunnel.DESCRIPTION))
                plain.getElements().add(part);
            for (Pin pin : part.getPins())
                pins.add(pin);
        }
        NetList nets = new NetList(plain);
        for (Pin pin : pins)
            nets.add(pin);
        Map<Object, Integer> first = new HashMap<>();
        List<Integer> groups = new ArrayList<>();
        for (Pin pin : pins) {
            Net net = nets.getNetOfPin(pin);
            groups.add(number(first, net == null ? pin.getPos() : net));
        }
        // Include loose wires. Joining one to an existing net must also fail.
        groups.add(nets.size());
        return groups;
    }

    private static int number(Map<Object, Integer> known, Object net) {
        known.putIfAbsent(net, known.size());
        return known.get(net);
    }

    @Override
    public void modify(Circuit circuit) {
        CircuitNotes.follow(circuit, moves);
        for (int i = 0; i < moves.length; i++)
            circuit.getElements().get(i).move(moves[i]);
        circuit.getWires().clear();
        for (Wire wire : wires)
            circuit.getWires().add(new Wire(wire));
        circuit.elementsMoved();
    }

    @Override
    public String toString() {
        return label;
    }
}
