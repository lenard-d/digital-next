/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import de.neemann.digital.core.element.PinDescription;
import de.neemann.digital.core.io.In;
import de.neemann.digital.core.io.Out;
import de.neemann.digital.core.wiring.Clock;
import de.neemann.digital.draw.elements.Circuit;
import de.neemann.digital.draw.elements.Pin;
import de.neemann.digital.draw.elements.VisualElement;
import de.neemann.digital.draw.elements.Wire;
import de.neemann.digital.draw.graphics.GraphicMinMax;
import de.neemann.digital.draw.graphics.Vector;
import de.neemann.digital.draw.shapes.RectShape;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static de.neemann.digital.draw.shapes.GenericShape.SIZE;

/**
 * The circuit on its grid: which part covers which place, and which net uses which grid line.
 * All costs that decide between two layouts are here.
 */
final class TidyBoard {
    static final int LEFT = 0;
    static final int RIGHT = 1;
    static final int UP = 2;
    static final int DOWN = 3;
    static final int[] DX = {-1, 1, 0, 0};
    static final int[] DY = {0, 0, -1, 1};

    /** The costs count half units, because a crossing of two nets is found once from each side. */
    static final int LENGTH = 2;
    static final int BEND = 10;
    static final int CROSSING = 7;
    static final int BRANCH = 2;
    /** A line close to a part, over a label or in front of a foreign pin. */
    static final int CLOSE = 4;
    /** A wire that does not leave a pin straight away from the part, or that branches at the pin. */
    static final int BESIDE_PIN = 24;
    private static final int COVERED = 30;
    static final int SLANTED = 150;
    private static final int OVERLAP = 200;
    private static final int TOUCHING = 40;
    private static final int LABEL_COVERED = 30;
    private static final int CROWDED = 6;
    private static final int UNALIGNED = 16;
    /** Parts of the same kind belong to one column if they are at most this many grid steps apart. */
    private static final int COLUMN_ROWS = 24;
    private static final int COLUMN_OFFSET = 3;

    private final Circuit circuit;
    private final List<Block> blocks = new ArrayList<>();
    private final List<Net> nets = new ArrayList<>();
    private final List<int[]> frames = new ArrayList<>();
    private final int left;
    private final int top;
    private final int width;
    private final int height;

    /** One entry for each piece between two neighbours on the grid: horizontal at 2 * point, vertical at 2 * point + 1. */
    private final int[] edgeNet;
    private final short[] edgeBody;
    private final short[] edgeClose;
    /** Number and sum of the owners of the pins at a point. All pins at one point have the same owner. */
    private final short[] pinCount;
    private final int[] pinSum;
    /** The same for the points in front of the pins. */
    private final short[] exitCount;
    private final int[] exitSum;

    /** Parts that move together. A loose wire end is a block without parts. */
    static final class Block {
        private final List<Integer> parts = new ArrayList<>();
        private final List<Terminal> terminals = new ArrayList<>();
        /** Body and body with label in pixels at the start: left, top, right, bottom. */
        private final List<int[]> bodies = new ArrayList<>();
        private final List<int[]> labels = new ArrayList<>();
        private int[] body;
        /** The same with labels. */
        private int[] outline;
        /** The grid lines that the body blocks, and those beside the body or over the label, at the start. */
        private int[] blocked;
        private int[] close;
        private String kind = "";
        private boolean movable = true;
        /** A text or a test. It has no pins, so its place does not matter. */
        private boolean free;
        private boolean input;
        private boolean output;
        private int dx;
        private int dy;

        boolean isMovable() {
            return movable;
        }

        /** @return true for an input of the circuit, it stands on the left */
        boolean isInput() {
            return input;
        }

        /** @return true for an output of the circuit, it stands on the right */
        boolean isOutput() {
            return output;
        }

        List<Terminal> terminals() {
            return terminals;
        }

        /** @return the grid column of the first pin */
        int x() {
            return terminals.isEmpty() ? Math.floorDiv(body[0], SIZE) + dx : terminals.get(0).x();
        }

        int y() {
            return terminals.isEmpty() ? Math.floorDiv(body[1], SIZE) + dy : terminals.get(0).y();
        }

        int dx() {
            return dx;
        }

        int dy() {
            return dy;
        }

        /** @return the bodies with labels in pixels at the start */
        int[] outline() {
            return outline;
        }
    }

    /** One place where a net meets a block. Pins at the same place are one terminal. */
    static final class Terminal {
        private final Block block;
        private final int x;
        private final int y;
        private final int side;
        private final boolean output;
        private Net net;

        private Terminal(Block block, int x, int y, int side, boolean output) {
            this.block = block;
            this.x = x;
            this.y = y;
            this.side = side;
            this.output = output;
        }

        Block block() {
            return block;
        }

        Net net() {
            return net;
        }

        int side() {
            return side;
        }

        boolean isOutput() {
            return output;
        }

        /** @return the place without the move of the block */
        int startX() {
            return x;
        }

        int startY() {
            return y;
        }

        int x() {
            return x + block.dx;
        }

        int y() {
            return y + block.dy;
        }
    }

    /** Everything that is connected by wires. */
    static final class Net {
        private final int index;
        private final List<Terminal> terminals = new ArrayList<>();
        private final List<Wire> wires = new ArrayList<>();
        /** The route on the grid, or null while the old wires stay. */
        private int[] route;
        private boolean changed;
        /** The user's wires are slanted or touch something, so they need a new route. */
        private boolean untidy;
        /** The straight pieces of the user's wires. */
        private int[] pieces;
        private boolean fixed;

        private Net(int index) {
            this.index = index;
        }

        int index() {
            return index;
        }

        List<Terminal> terminals() {
            return terminals;
        }

        int[] route() {
            return route;
        }

        int[] pieces() {
            return pieces;
        }

        boolean isUntidy() {
            return untidy;
        }

        /** @return true if the wires must stay as they are */
        boolean isFixed() {
            return fixed;
        }
    }

    /**
     * @param circuit  the circuit, it is not changed
     * @param selected the parts that may move, or null for all
     * @param wires    the selected wires, their nets may get a new route
     * @param pinned   parts that must not move
     */
    TidyBoard(Circuit circuit, Set<VisualElement> selected, Set<Wire> wires, Set<VisualElement> pinned) {
        this.circuit = circuit;
        int[] range = range(circuit);
        int margin = margin(range);
        // Free space around the circuit, so that a wire can go around and a new layout has room.
        left = range[0] - margin;
        top = range[1] - margin;
        width = range[2] - range[0] + 2 * margin + 1;
        height = range[3] - range[1] + 2 * margin + 1;
        int points = Math.multiplyExact(width, height);
        edgeNet = new int[Math.multiplyExact(points, 2)];
        edgeBody = new short[2 * points];
        edgeClose = new short[2 * points];
        pinCount = new short[points];
        pinSum = new int[points];
        exitCount = new short[points];
        exitSum = new int[points];

        createBlocks(selected, pinned);
        createNets(selected, wires);
        for (Block block : blocks) {
            findCovered(block);
            put(block, 1);
        }
        for (Net net : nets)
            readRoute(net);
    }

    /** Empty space around the circuit, so that a part can move out and a wire can go around. */
    private static int margin(int[] range) {
        return 24 + Math.max(range[2] - range[0], range[3] - range[1]) / 2;
    }

    /** @return the number of grid points that a board for this circuit needs, 0 for an empty circuit */
    static long size(Circuit circuit) {
        if (circuit.getElements().isEmpty() && circuit.getWires().isEmpty())
            return 0;
        int[] range = range(circuit);
        long margin = 2L * margin(range) + 1;
        return (range[2] - range[0] + margin) * (range[3] - range[1] + margin);
    }

    private static int[] range(Circuit circuit) {
        int[] r = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (VisualElement ve : circuit.getElements()) {
            GraphicMinMax box = ve.getMinMax(true);
            extend(r, box.getMin());
            extend(r, box.getMax());
        }
        for (Wire w : circuit.getWires()) {
            extend(r, w.p1);
            extend(r, w.p2);
        }
        return r;
    }

    private static void extend(int[] r, Vector v) {
        r[0] = Math.min(r[0], Math.floorDiv(v.x, SIZE));
        r[1] = Math.min(r[1], Math.floorDiv(v.y, SIZE));
        r[2] = Math.max(r[2], Math.floorDiv(v.x, SIZE) + 1);
        r[3] = Math.max(r[3], Math.floorDiv(v.y, SIZE) + 1);
    }

    // ---------- reading the circuit ----------

    private void createBlocks(Set<VisualElement> selected, Set<VisualElement> pinned) {
        List<VisualElement> parts = circuit.getElements();
        Map<Vector, Integer> first = new HashMap<>();
        Set<Vector> wireEnds = new HashSet<>();
        for (Wire w : circuit.getWires()) {
            wireEnds.add(w.p1);
            wireEnds.add(w.p2);
        }
        int[] group = new int[parts.size()];
        for (int i = 0; i < group.length; i++) {
            group[i] = i;
            // Two pins at the same place are connected without a wire. These parts stay together if there is room for the wires.
            for (Pin pin : parts.get(i).getPins()) {
                Integer other = first.putIfAbsent(pin.getPos(), i);
                if (other != null && !wireEnds.contains(pin.getPos()) && !blocksPin(parts.get(i), parts.get(other)) && !blocksPin(parts.get(other), parts.get(i)))
                    group[root(group, i)] = root(group, other);
            }
        }
        Map<Integer, Block> byRoot = new LinkedHashMap<>();
        for (int i = 0; i < group.length; i++) {
            Block block = byRoot.computeIfAbsent(root(group, i), k -> new Block());
            VisualElement part = parts.get(i);
            block.parts.add(i);
            block.input |= part.equalsDescription(In.DESCRIPTION) || part.equalsDescription(Clock.DESCRIPTION);
            block.output |= part.equalsDescription(Out.DESCRIPTION);
            block.free = selected == null && part.getPins().size() == 0;
            block.kind += part.getElementName() + ' ' + part.getRotate() + ' ' + part.getPins().size() + ' ';
            if ((selected != null && !selected.contains(part)) || pinned.contains(part) || part.getPins().size() == 0)
                block.movable = false;
            if (part.getShape() instanceof RectShape) {
                frames.add(box(part, false));
                continue;
            }
            block.bodies.add(box(part, false));
            block.labels.add(box(part, true));
            readPins(block, part);
        }
        for (Block block : byRoot.values()) {
            block.body = union(block.bodies);
            block.outline = union(block.labels);
            if (block.body != null)
                blocks.add(block);
        }
    }

    /** @return true if a body stands in front of a pin of the other part that needs a wire */
    private static boolean blocksPin(VisualElement body, VisualElement part) {
        int[] own = box(part, false);
        int[] b = box(body, false);
        for (Pin pin : part.getPins()) {
            Vector p = pin.getPos();
            if (isPinAt(body, p))
                continue;
            int side = side(own, p, pin.getDirection());
            int x = p.x + DX[side] * SIZE / 2;
            int y = p.y + DY[side] * SIZE / 2;
            if (x > b[0] && x < b[2] && y > b[1] && y < b[3])
                return true;
        }
        return false;
    }

    private static boolean isPinAt(VisualElement part, Vector pos) {
        for (Pin pin : part.getPins())
            if (pin.getPos().equals(pos))
                return true;
        return false;
    }

    private static int root(int[] group, int i) {
        int r = i;
        while (group[r] != r)
            r = group[r];
        return r;
    }

    private static int[] box(VisualElement part, boolean label) {
        GraphicMinMax box = part.getMinMax(label);
        return new int[]{box.getMin().x, box.getMin().y, box.getMax().x, box.getMax().y};
    }

    private static int[] union(List<int[]> boxes) {
        int[] all = null;
        for (int[] b : boxes)
            all = all == null ? b.clone() : new int[]{Math.min(all[0], b[0]), Math.min(all[1], b[1]),
                    Math.max(all[2], b[2]), Math.max(all[3], b[3])};
        return all;
    }

    private static void readPins(Block block, VisualElement part) {
        int[] box = box(part, false);
        // A constant is only a text beside its pin.
        if (box[2] - box[0] <= 4)
            box = box(part, true);
        for (Pin pin : part.getPins()) {
            Vector p = pin.getPos();
            if (Math.floorMod(p.x, SIZE) != 0 || Math.floorMod(p.y, SIZE) != 0)
                block.movable = false;
            int gx = Math.floorDiv(p.x, SIZE);
            int gy = Math.floorDiv(p.y, SIZE);
            boolean output = pin.getDirection() == PinDescription.Direction.output;
            boolean known = false;
            for (Terminal t : block.terminals)
                known |= t.x == gx && t.y == gy;
            if (!known)
                block.terminals.add(new Terminal(block, gx, gy, side(box, p, pin.getDirection()), output));
        }
    }

    /** The border of the body that is closest to the pin. */
    private static int side(int[] box, Vector p, PinDescription.Direction direction) {
        int[] distance = {p.x - box[0], box[2] - p.x, p.y - box[1], box[3] - p.y};
        int[] order = direction == PinDescription.Direction.both ? new int[]{UP, DOWN, LEFT, RIGHT} : new int[]{LEFT, RIGHT, UP, DOWN};
        int best = order[0];
        for (int side : order)
            if (distance[side] < distance[best])
                best = side;
        return best;
    }

    private void createNets(Set<VisualElement> selected, Set<Wire> selectedWires) {
        Map<Vector, Net> byPoint = new HashMap<>();
        Map<Vector, List<Wire>> ends = new LinkedHashMap<>();
        for (Wire w : circuit.getWires()) {
            ends.computeIfAbsent(w.p1, k -> new ArrayList<>()).add(w);
            ends.computeIfAbsent(w.p2, k -> new ArrayList<>()).add(w);
        }
        Set<Wire> known = new HashSet<>();
        for (Vector start : ends.keySet()) {
            if (byPoint.containsKey(start))
                continue;
            Net net = new Net(nets.size());
            nets.add(net);
            List<Vector> open = new ArrayList<>();
            open.add(start);
            byPoint.put(start, net);
            for (int i = 0; i < open.size(); i++)
                for (Wire w : ends.get(open.get(i))) {
                    if (known.add(w))
                        net.wires.add(w);
                    for (Vector v : new Vector[]{w.p1, w.p2})
                        if (byPoint.putIfAbsent(v, net) == null)
                            open.add(v);
                }
            net.fixed = selected != null && net.wires.stream().noneMatch(selectedWires::contains);
        }
        Set<Vector> pins = new HashSet<>();
        // Two blocks can share a place without a wire. They need one as soon as one of them moves.
        for (Block block : blocks)
            for (Terminal t : block.terminals) {
                Vector pos = new Vector(t.x * SIZE, t.y * SIZE);
                if (!pins.add(pos) && !byPoint.containsKey(pos)) {
                    Net net = new Net(nets.size());
                    net.fixed = selected != null;
                    nets.add(net);
                    byPoint.put(pos, net);
                }
            }
        for (Block block : blocks)
            for (Terminal t : block.terminals) {
                Vector pos = new Vector(t.x * SIZE, t.y * SIZE);
                t.net = byPoint.get(pos);
                if (t.net == null)
                    continue;
                t.net.terminals.add(t);
                if (selected != null && block.movable)
                    t.net.fixed = false;
            }
        for (Map.Entry<Vector, List<Wire>> end : ends.entrySet())
            if (end.getValue().size() == 1 && !pins.contains(end.getKey()))
                addLooseEnd(end.getKey(), byPoint.get(end.getKey()), selected != null);
        for (Net net : nets) {
            boolean onGrid = true;
            for (Wire w : net.wires)
                onGrid &= isOnGrid(w);
            // A loop of wires or a loose piece has nothing to connect.
            if (!onGrid || net.terminals.stream().allMatch(t -> t.block.parts.isEmpty()) || net.terminals.size() < 2)
                net.fixed = true;
            if (net.fixed)
                for (Terminal t : net.terminals)
                    t.block.movable = false;
        }
    }

    /** A wire that ends nowhere is unfinished work. Keep its end. */
    private void addLooseEnd(Vector pos, Net net, boolean stays) {
        Block block = new Block();
        block.movable = !stays;
        block.body = new int[]{pos.x, pos.y, pos.x, pos.y};
        block.outline = block.body;
        Terminal t = new Terminal(block, Math.floorDiv(pos.x, SIZE), Math.floorDiv(pos.y, SIZE), LEFT, false);
        t.net = net;
        block.terminals.add(t);
        net.terminals.add(t);
        blocks.add(block);
    }

    private void readRoute(Net net) {
        Set<Integer> route = new LinkedHashSet<>();
        for (Wire w : net.wires) {
            boolean vertical = w.p1.x == w.p2.x;
            if ((!vertical && w.p1.y != w.p2.y) || !isOnGrid(w)) {
                net.untidy = true;
                continue;
            }
            int p = point(Math.floorDiv(Math.min(w.p1.x, w.p2.x), SIZE), Math.floorDiv(Math.min(w.p1.y, w.p2.y), SIZE));
            int steps = Math.max(Math.abs(w.p1.x - w.p2.x), Math.abs(w.p1.y - w.p2.y)) / SIZE;
            for (int i = 0; i < steps; i++)
                route.add(2 * (p + i * (vertical ? width : 1)) + (vertical ? 1 : 0));
        }
        net.pieces = route.stream().mapToInt(Integer::intValue).toArray();
        if (net.fixed) {
            // These lines stay in any case, so nothing else may use them.
            for (int e : net.pieces)
                edgeNet[e] = net.index + 1;
            if (!net.untidy)
                net.route = net.pieces;
        } else if (!net.untidy && isFree(net, net.pieces))
            setRoute(net, net.pieces);
        else
            net.untidy = true;
        net.changed = false;
    }

    private static boolean isOnGrid(Wire w) {
        return Math.floorMod(w.p1.x, SIZE) == 0 && Math.floorMod(w.p1.y, SIZE) == 0
                && Math.floorMod(w.p2.x, SIZE) == 0 && Math.floorMod(w.p2.y, SIZE) == 0;
    }

    /** A line over a foreign pin or on a foreign wire looks connected. Such a net needs a new route. */
    private boolean isFree(Net net, int[] edges) {
        for (int e : edges)
            if (!isFree(net, e, edges))
                return false;
        return true;
    }

    private boolean isFree(Net net, int e, int[] edges) {
        if (edgeNet[e] != 0)
            return false;
        for (int p : new int[]{e / 2, otherEnd(e)}) {
            if (pinOwner(p) != 0 && pinOwner(p) != net.index + 1)
                return false;
            if (foreignAt(p, net.index + 1) && !(isStraight(p, edgeOwner(p)) && isStraightIn(p, edges)))
                return false;
        }
        return true;
    }

    private int otherEnd(int e) {
        return e / 2 + ((e & 1) == 0 ? 1 : width);
    }

    /**
     * Finds the part of an old route that can stay after a move: the largest connected piece without loose ends
     *
     * @param net   the net, it has no route
     * @param edges the old route
     * @return the lines that stay, may be empty
     */
    int[] usable(Net net, int[] edges) {
        int[] free = Arrays.stream(edges).filter(e -> edgeBody[e] == 0 && isFree(net, e, edges)).toArray();
        Map<Integer, List<Integer>> at = new LinkedHashMap<>();
        for (int e : free) {
            at.computeIfAbsent(e / 2, k -> new ArrayList<>()).add(e);
            at.computeIfAbsent(otherEnd(e), k -> new ArrayList<>()).add(e);
        }
        Set<Integer> pins = new HashSet<>();
        for (Terminal t : net.terminals)
            pins.add(point(t.x(), t.y()));
        List<Integer> best = List.of();
        int bestPins = 0;
        Set<Integer> known = new HashSet<>();
        for (int start : at.keySet()) {
            if (!known.add(start))
                continue;
            List<Integer> points = new ArrayList<>(List.of(start));
            for (int i = 0; i < points.size(); i++)
                for (int e : at.get(points.get(i)))
                    for (int p : new int[]{e / 2, otherEnd(e)})
                        if (known.add(p))
                            points.add(p);
            int count = (int) points.stream().filter(pins::contains).count();
            if (count > bestPins || count == bestPins && points.size() > best.size()) {
                best = points;
                bestPins = count;
            }
        }
        if (bestPins == 0)
            return new int[0];
        List<Integer> ends = new ArrayList<>(best);
        for (int i = 0; i < ends.size(); i++) {
            int p = ends.get(i);
            if (at.get(p).size() != 1 || pins.contains(p))
                continue;
            int e = at.get(p).get(0);
            for (int q : new int[]{e / 2, otherEnd(e)}) {
                at.get(q).remove((Integer) e);
                ends.add(q);
            }
        }
        Set<Integer> left = new LinkedHashSet<>();
        for (int p : best) {
            // Digital joins two pieces in one line, so a pin in the middle has no connection.
            if (pins.contains(p) && at.get(p).size() == 2 && Math.abs(at.get(p).get(0) - at.get(p).get(1)) % 2 == 0)
                return new int[0];
            left.addAll(at.get(p));
        }
        return left.stream().mapToInt(Integer::intValue).toArray();
    }

    private boolean isStraightIn(int p, int[] edges) {
        int mask = 0;
        for (int e : edges)
            for (int d = 0; d < 4; d++)
                if (edge(p, d) == e)
                    mask |= 1 << d;
        return mask == (1 << LEFT | 1 << RIGHT) || mask == (1 << UP | 1 << DOWN);
    }

    private int edgeOwner(int p) {
        for (int d = 0; d < 4; d++)
            if (edgeNet[edge(p, d)] != 0)
                return edgeNet[edge(p, d)];
        return 0;
    }

    private boolean isStraight(int p, int owner) {
        boolean l = edgeNet[edge(p, LEFT)] == owner;
        boolean r = edgeNet[edge(p, RIGHT)] == owner;
        boolean u = edgeNet[edge(p, UP)] == owner;
        boolean d = edgeNet[edge(p, DOWN)] == owner;
        return l && r && !u && !d || u && d && !l && !r;
    }

    // ---------- grid ----------

    int point(int x, int y) {
        return (y - top) * width + x - left;
    }

    int column(int p) {
        return p % width + left;
    }

    int row(int p) {
        return p / width + top;
    }

    int width() {
        return width;
    }

    int points() {
        return pinSum.length;
    }

    /** @return the number of the piece that leads from the point into the direction */
    int edge(int p, int direction) {
        switch (direction) {
            case LEFT:
                return 2 * (p - 1);
            case RIGHT:
                return 2 * p;
            case UP:
                return 2 * (p - width) + 1;
            default:
                return 2 * p + 1;
        }
    }

    int neighbour(int p, int direction) {
        return p + DX[direction] + DY[direction] * width;
    }

    /** @return true if the point is inside the area with one free line at the border */
    boolean isInside(int x, int y) {
        return x > left && y > top && x < left + width - 1 && y < top + height - 1;
    }

    boolean isTaken(int edge) {
        return edgeNet[edge] != 0;
    }

    /** @return true if this line goes through the body of a part */
    boolean isCovered(int edge) {
        return edgeBody[edge] != 0;
    }

    /** @return the net on this line or null */
    Net netAt(int edge) {
        return edgeNet[edge] == 0 ? null : nets.get(edgeNet[edge] - 1);
    }

    int placeCost(int edge) {
        return edgeClose[edge] * CLOSE + (isCovered(edge) ? COVERED : 0);
    }

    /** @return the owner of the pin at this point: 0 for no pin, -1 for a pin without a net, otherwise net + 1 */
    int pinOwner(int p) {
        return pinCount[p] == 0 ? 0 : pinSum[p] / pinCount[p];
    }

    int exitCost(int p, int owner) {
        return exitSum[p] == exitCount[p] * owner ? 0 : CLOSE;
    }

    /** @return true if a line of another net goes through this point */
    boolean foreignAt(int p, int owner) {
        for (int d = 0; d < 4; d++) {
            int o = edgeNet[edge(p, d)];
            if (o != 0 && o != owner)
                return true;
        }
        return false;
    }

    /** @return true if a line of another net can be crossed here in this direction */
    boolean canCross(int p, int direction, int owner) {
        int a = direction == LEFT || direction == RIGHT ? UP : LEFT;
        int o1 = edgeNet[edge(p, a)];
        int o2 = edgeNet[edge(p, a + 1)];
        return o1 != 0 && o1 == o2 && o1 != owner && edgeNet[edge(p, direction)] == 0 && edgeNet[edge(p, direction ^ 1)] == 0;
    }

    /** @return true if the route of the net reaches this pin */
    boolean isAtPoint(Net net, Terminal t) {
        for (int d = 0; d < 4; d++)
            if (hasLine(point(t.x(), t.y()), d, net.index + 1))
                return true;
        return false;
    }

    boolean hasLine(int p, int direction, int owner) {
        return edgeNet[edge(p, direction)] == owner;
    }

    private boolean hasSideLine(int p, int direction, int owner) {
        int side = direction <= RIGHT ? UP : LEFT;
        return hasLine(p, side, owner) || hasLine(p, side + 1, owner);
    }

    // ---------- parts on the grid ----------

    private void findCovered(Block block) {
        List<Integer> blocked = new ArrayList<>();
        List<Integer> close = new ArrayList<>();
        for (int i = 0; i < block.bodies.size(); i++) {
            int[] body = block.bodies.get(i);
            int[] label = block.labels.get(i);
            cover(body, -4, false, blocked);
            cover(body, 8, true, close);
            if (!Arrays.equals(body, label))
                cover(label, -2, true, close);
        }
        // The way from a pin to the border of the body stays open.
        for (Terminal t : block.terminals)
            for (int p = point(t.x, t.y), i = 0; i < 3; i++, p = neighbour(p, t.side))
                blocked.removeAll(List.of(edge(p, t.side)));
        block.blocked = blocked.stream().mapToInt(Integer::intValue).toArray();
        block.close = close.stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * Finds the grid lines in a box
     *
     * @param box    the box
     * @param grow   makes the box larger, or smaller if negative
     * @param middle true for the lines that have their middle in the box, false for all that touch it
     * @param found  the lines are added here
     */
    private void cover(int[] box, int grow, boolean middle, List<Integer> found) {
        int x1 = box[0] - grow;
        int y1 = box[1] - grow;
        int x2 = box[2] + grow;
        int y2 = box[3] + grow;
        int half = middle ? 0 : SIZE / 2;
        for (int y = Math.floorDiv(y1, SIZE); y * SIZE < y2; y++)
            for (int x = Math.floorDiv(x1, SIZE); x * SIZE < x2; x++) {
                int middleX = x * SIZE + SIZE / 2;
                int middleY = y * SIZE + SIZE / 2;
                if (y * SIZE > y1 && middleX > x1 - half && middleX < x2 + half)
                    found.add(2 * point(x, y));
                if (x * SIZE > x1 && middleY > y1 - half && middleY < y2 + half)
                    found.add(2 * point(x, y) + 1);
            }
    }

    private int shift(Block block) {
        return block.dy * width + block.dx;
    }

    private void put(Block block, int sign) {
        int shift = 2 * shift(block);
        for (int e : block.blocked)
            edgeBody[e + shift] += sign;
        for (int e : block.close)
            edgeClose[e + shift] += sign;
        for (Terminal t : block.terminals) {
            int p = point(t.x(), t.y());
            int owner = t.net == null ? -1 : t.net.index + 1;
            pinCount[p] += sign;
            pinSum[p] += sign * owner;
            if (t.net != null && !block.parts.isEmpty()) {
                exitCount[neighbour(p, t.side)] += sign;
                exitSum[neighbour(p, t.side)] += sign * owner;
            }
        }
    }

    /** Moves a block. The routes of its nets must be cleared before. */
    void move(Block block, int dx, int dy) {
        put(block, -1);
        block.dx += dx;
        block.dy += dy;
        put(block, 1);
    }

    /** Removes loose wire ends from all nets that connect at least two pins. They mean nothing at a new place. */
    void dropLooseEnds() {
        blocks.removeIf(block -> {
            if (!block.parts.isEmpty() || !block.movable)
                return false;
            Net net = block.terminals.get(0).net;
            if (net.terminals.stream().filter(t -> !t.block.parts.isEmpty()).count() < 2)
                return false;
            put(block, -1);
            net.terminals.removeAll(block.terminals);
            return true;
        });
    }

    /** @return true if the user has drawn rectangles around parts */
    boolean hasFrames() {
        return !frames.isEmpty();
    }

    /**
     * Moves many blocks at once. Their nets lose the routes and need new ones.
     *
     * @param places the new places, as moves from the start
     * @param below  a free row. Texts and tests go there if they are in the way.
     * @return false if there is no room
     */
    boolean replace(Map<Block, int[]> places, int below) {
        for (Map.Entry<Block, int[]> e : places.entrySet())
            for (Terminal t : e.getKey().terminals)
                if (t.net != null) {
                    clearRoute(t.net);
                    t.net.untidy = true;
                }
        for (Map.Entry<Block, int[]> e : places.entrySet()) {
            Block block = e.getKey();
            int dx = e.getValue()[0] - block.dx;
            int dy = e.getValue()[1] - block.dy;
            if (!fits(block, dx, dy))
                return false;
            move(block, dx, dy);
        }
        int x = Integer.MAX_VALUE;
        for (Block block : places.keySet())
            x = Math.min(x, Math.floorDiv(block.outline[0], SIZE) + block.dx);
        for (Block block : blocks) {
            if (places.containsKey(block) || !overlaps(block))
                continue;
            if (!block.free)
                return false;
            int dx = x - Math.floorDiv(block.outline[0], SIZE) - block.dx;
            int dy = below - Math.floorDiv(block.outline[1], SIZE) - block.dy;
            if (!fits(block, dx, dy))
                return false;
            move(block, dx, dy);
            x += Math.floorDiv(block.outline[2] - block.outline[0], SIZE) + 3;
        }
        return places.keySet().stream().allMatch(this::hasFreePins);
    }

    private boolean fits(Block block, int dx, int dy) {
        for (int[] b : block.labels)
            if (!isInside(Math.floorDiv(b[0], SIZE) + block.dx + dx - 2, Math.floorDiv(b[1], SIZE) + block.dy + dy - 2)
                    || !isInside(Math.floorDiv(b[2], SIZE) + block.dx + dx + 3, Math.floorDiv(b[3], SIZE) + block.dy + dy + 3))
                return false;
        return true;
    }

    /**
     * Finds the nets that must give way before a block moves
     *
     * @param block the block
     * @param dx    the step to the right
     * @param dy    the step down
     * @param inWay the nets in the way are added here
     * @return false if the block has no place there
     */
    boolean findInWay(Block block, int dx, int dy, Set<Net> inWay) {
        if (!fits(block, dx, dy))
            return false;
        if (!sameFrames(block, dx, dy))
            return false;
        int shift = shift(block) + dy * width + dx;
        for (int e : block.blocked)
            if (edgeNet[e + 2 * shift] != 0)
                inWay.add(nets.get(edgeNet[e + 2 * shift] - 1));
        for (Terminal t : block.terminals) {
            int p = point(t.x() + dx, t.y() + dy);
            for (int d = 0; d < 4; d++) {
                int owner = edgeNet[edge(p, d)];
                if (owner != 0)
                    inWay.add(nets.get(owner - 1));
            }
        }
        for (Net net : inWay)
            if (net.fixed)
                return false;
        return true;
    }

    /** @return true if every pin of the block has its place for itself, called after the move */
    boolean hasFreePins(Block block) {
        for (Terminal t : block.terminals)
            if (pinCount[point(t.x(), t.y())] != 1)
                return false;
        return true;
    }

    /** A part stays inside the rectangles that the user has drawn around it. */
    private boolean sameFrames(Block block, int dx, int dy) {
        for (int[] f : frames) {
            int x = (block.body[0] + block.body[2]) / 2 + block.dx * SIZE;
            int y = (block.body[1] + block.body[3]) / 2 + block.dy * SIZE;
            boolean inside = x > f[0] && x < f[2] && y > f[1] && y < f[3];
            boolean then = x + dx * SIZE > f[0] && x + dx * SIZE < f[2] && y + dy * SIZE > f[1] && y + dy * SIZE < f[3];
            if (inside != then)
                return false;
        }
        return true;
    }

    // ---------- routes ----------

    void setRoute(Net net, int[] edges) {
        for (int e : edges)
            edgeNet[e] = net.index + 1;
        net.route = edges;
        net.changed = true;
    }

    void clearRoute(Net net) {
        if (net.route != null)
            for (int e : net.route)
                edgeNet[e] = 0;
        net.route = null;
    }

    // ---------- costs ----------

    /** What a reader of the drawing sees: the number of bends and crossings and the length of the wires. */
    static final class Look {
        private int bends;
        private int crossings;
        private int length;
        private long cost;

        boolean isStraight() {
            return bends == 0 && crossings == 0;
        }

        long cost() {
            return cost;
        }

        /** @return the cost without everything that depends on other nets */
        long drawing() {
            return (long) LENGTH * length + (long) BEND * bends;
        }

        /** @return true if nothing is worse than in the other drawing */
        boolean isNowhereWorseThan(Look other) {
            return !hasMoreCornersThan(other) && length <= other.length;
        }

        boolean hasMoreCornersThan(Look other) {
            return bends > other.bends || crossings > other.crossings;
        }
    }

    /**
     * @param nets the nets, a crossing between two of them is found twice
     * @return the look and the cost of these nets
     */
    Look look(Set<Net> nets) {
        Look look = new Look();
        for (Net net : nets)
            addLook(net, nets, look);
        return look;
    }

    private void addLook(Net net, Set<Net> counted, Look look) {
        if (net.route == null) {
            // Also a net that only touches something else must get a new route.
            look.cost += SLANTED;
            for (Wire w : net.wires) {
                look.cost += (long) (LENGTH * Math.hypot((double) w.p1.x - w.p2.x, (double) w.p1.y - w.p2.y) / SIZE);
                if (w.p1.x != w.p2.x && w.p1.y != w.p2.y)
                    look.cost += SLANTED;
            }
            addOldLines(net, look);
            return;
        }
        int owner = net.index + 1;
        for (Terminal t : net.terminals)
            for (int d = 0; d < 4; d++)
                if (hasLine(point(t.x(), t.y()), d, owner))
                    look.cost += pinCost(t, d);
        look.length += net.route.length;
        look.cost += (long) LENGTH * net.route.length;
        addLines(net.route, owner, counted, look);
    }

    private void addLines(int[] edges, int owner, Set<Net> counted, Look look) {
        for (int e : edges) {
            look.cost += placeCost(e);
            boolean horizontal = (e & 1) == 0;
            addPoint(e / 2, horizontal ? RIGHT : DOWN, owner, counted, look);
            addPoint(e / 2 + (horizontal ? 1 : width), horizontal ? LEFT : UP, owner, counted, look);
        }
    }

    /** The straight pieces of an untidy net have corners and crossings too. Without them its new route looks too expensive. */
    private void addOldLines(Net net, Look look) {
        int owner = net.index + 1;
        int[] free = Arrays.stream(net.pieces).filter(e -> edgeNet[e] == 0).toArray();
        for (int e : free)
            edgeNet[e] = owner;
        // The other nets do not see these lines, so each crossing counts for both sides here.
        addLines(free, owner, Set.of(), look);
        for (int e : free)
            edgeNet[e] = 0;
    }

    /** @return the cost of a line that leaves the pin in this direction */
    int pinCost(Terminal t, int direction) {
        return direction == t.side || t.block.parts.isEmpty() ? 0 : BESIDE_PIN;
    }

    /** Counts a point only from the first of its lines. */
    private void addPoint(int p, int from, int owner, Set<Net> counted, Look look) {
        int mask = 0;
        int foreign = 0;
        for (int d = 0; d < 4; d++) {
            int o = edgeNet[edge(p, d)];
            if (o == owner)
                mask |= 1 << d;
            else if (o != 0)
                foreign = o;
        }
        if (Integer.numberOfTrailingZeros(mask) != from)
            return;
        look.cost += exitCost(p, owner);
        if (foreign != 0) {
            int seen = counted.contains(nets.get(foreign - 1)) ? 1 : 2;
            look.crossings += seen;
            look.cost += (long) seen * CROSSING;
        }
        int lines = Integer.bitCount(mask);
        if (lines > 2)
            look.cost += BRANCH * (lines - 2);
        else if (lines == 2 && mask != (1 << LEFT | 1 << RIGHT) && mask != (1 << UP | 1 << DOWN)) {
            look.bends++;
            look.cost += BEND;
        }
    }

    /** @return the cost of the place of a block among the others */
    int cost(Block block, Set<Block> together) {
        int cost = 0;
        boolean aligned = false;
        boolean near = false;
        for (Block other : blocks) {
            if (other == block || other.parts.isEmpty() || block.parts.isEmpty())
                continue;
            int gapX = gap(block, other, block.body, other.body, 0);
            int gapY = gap(block, other, block.body, other.body, 1);
            if (!together.contains(other)) {
                if (gapX < 0 && gapY < 0)
                    cost += OVERLAP;
                else if (gap(block, other, block.outline, other.outline, 0) < 0 && gap(block, other, block.outline, other.outline, 1) < 0)
                    cost += LABEL_COVERED;
                else if (gapX < SIZE - 8 && gapY < SIZE / 2 - 2)
                    cost += TOUCHING;
                else if (gapX < 2 * SIZE - 8 && gapY < SIZE / 2 - 2)
                    // Wires need room for a bend between two parts.
                    cost += CROWDED;
            }
            if (block.kind.equals(other.kind)) {
                int dx = Math.abs(other.x() - block.x());
                int dy = Math.abs(other.y() - block.y());
                aligned |= dx == 0 && dy <= COLUMN_ROWS || dy == 0 && dx <= COLUMN_ROWS;
                near |= dx <= COLUMN_ROWS && dy <= COLUMN_ROWS;
            }
        }
        return near && !aligned ? cost + UNALIGNED : cost;
    }

    /** @return true if the block and another one cover each other */
    boolean overlaps(Block block) {
        for (Block other : blocks)
            if (other != block && gap(block, other, block.body, other.body, 0) < 0 && gap(block, other, block.body, other.body, 1) < 0)
                return true;
        return false;
    }

    private static int gap(Block a, Block b, int[] boxA, int[] boxB, int axis) {
        int shift = SIZE * (axis == 0 ? b.dx - a.dx : b.dy - a.dy);
        return Math.max(boxB[axis] + shift - boxA[axis + 2], boxA[axis] - boxB[axis + 2] - shift);
    }

    /** @return the parts of the same kind that are almost in the same column */
    List<Block> columnOf(Block block) {
        List<Block> column = new ArrayList<>();
        for (Block other : blocks) {
            int dx = Math.abs(other.x() - block.x());
            if (block.kind.equals(other.kind) && dx > 0 && dx <= COLUMN_OFFSET && Math.abs(other.y() - block.y()) <= COLUMN_ROWS)
                column.add(other);
        }
        return column;
    }

    List<Block> blocks() {
        return blocks;
    }

    /** @return true if the circuit had slanted wires or wires that touch something */
    boolean isUntidy() {
        return nets.stream().anyMatch(Net::isUntidy);
    }

    /** @return true if at least half of the nets that may change are untidy */
    boolean isMostlyUntidy() {
        long all = nets.stream().filter(net -> !net.fixed).count();
        return 2 * nets.stream().filter(net -> !net.fixed && net.untidy).count() >= all;
    }

    List<Net> nets() {
        return nets;
    }

    // ---------- result ----------

    /** @return the moves of the parts in pixels, by their index in the circuit */
    Vector[] moves() {
        Vector[] moves = new Vector[circuit.getElements().size()];
        Arrays.fill(moves, new Vector(0, 0));
        for (Block block : blocks)
            for (int part : block.parts)
                moves[part] = new Vector(block.dx * SIZE, block.dy * SIZE);
        return moves;
    }

    /** @return the wires of all nets */
    ArrayList<Wire> wires() {
        ArrayList<Wire> wires = new ArrayList<>();
        for (Net net : nets) {
            if (net.route == null || !net.changed) {
                for (Wire w : net.wires)
                    wires.add(new Wire(w));
                continue;
            }
            int owner = net.index + 1;
            for (int e : net.route) {
                int d = (e & 1) == 0 ? RIGHT : DOWN;
                int p = e / 2;
                // Start only at the first piece of a wire. Digital connects wires at their ends, so a branch ends a wire.
                if (hasLine(p, d ^ 1, owner) && !hasSideLine(p, d, owner))
                    continue;
                int q = neighbour(p, d);
                while (hasLine(q, d, owner) && !hasSideLine(q, d, owner))
                    q = neighbour(q, d);
                wires.add(new Wire(position(p), position(q)));
            }
        }
        return wires;
    }

    private Vector position(int p) {
        return new Vector(column(p) * SIZE, row(p) * SIZE);
    }
}
